package com.shekh.bddm.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.shekh.bddm.data.FallbackHostCache
import com.shekh.bddm.data.FallbackTransport
import com.shekh.bddm.data.NetworkFallbackPolicy
import com.shekh.bddm.data.FallbackNavigationTracker
import com.shekh.bddm.data.FinishKind
import com.shekh.bddm.data.TimerAction
import com.shekh.bddm.data.TimerDecision
import com.shekh.bddm.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * Item 218: manages on-demand alternate network (Wi-Fi <-> Mobile Data) acquisition
 * and routes WebView traffic through a local loopback proxy when a site fails on the
 * device's default network. Downloads in the Go engine remain on the normal system
 * path so the Wi-Fi-only download setting is never bypassed.
 */
object BrowserNetworkFallback {
    private const val REQUEST_TIMEOUT_MS = 15_000
    private const val DIAL_TIMEOUT_MS = 12_000

    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { r ->
        if (Looper.myLooper() == Looper.getMainLooper()) r.run() else main.post(r)
    }

    private var cm: ConnectivityManager? = null
    private var prefs: Prefs? = null

    @Volatile
    var defaultTransport: FallbackTransport? = null
        private set

    private var defaultNetworkId: Network? = null

    // Held alternate network (requested on demand via ConnectivityManager.requestNetwork).
    private var altCallback: ConnectivityManager.NetworkCallback? = null
    private var altTransport: FallbackTransport? = null
    @Volatile
    private var altNetwork: Network? = null
    private val pendingWaiters = ArrayList<(Network?) -> Unit>()
    private var requestingAlt = false

    // Loopback proxy + ProxyController state.
    private var proxy: LoopbackNetworkProxy? = null
    private var proxyTransport: FallbackTransport? = null
    private var proxyOverridePort: Int = -1

    /** Per-site memory of which fallback transport worked recently. */
    val hostCache = FallbackHostCache()

    /** Per-tab active fallback transport, observed by BrowserActivity for the address bar indicator. */
    private val _tabTransports = MutableStateFlow<Map<String, FallbackTransport>>(emptyMap())
    val tabTransports: StateFlow<Map<String, FallbackTransport>> = _tabTransports.asStateFlow()

    /** Per-tab pending "Opened using ..." notice to show once the fallback load commits. */
    private val pendingNotices = ConcurrentHashMap<String, FallbackTransport>()

    /** Per-tab URL that already had a fallback attempt during this load (prevents infinite loops). */
    private val attemptedUrl = ConcurrentHashMap<String, String>()

    /** Item 219: per-tab navigation state; the hang timer starts when the main-frame request starts. */
    private val trackers = ConcurrentHashMap<String, FallbackNavigationTracker>()

    /** Per-tab hang-detection runnable. */
    private val hangRunnables = ConcurrentHashMap<String, Runnable>()

    private fun tracker(tabId: String): FallbackNavigationTracker =
        trackers.getOrPut(tabId) { FallbackNavigationTracker() }

    /** Per-tab action when the hang timer fires, registered by the tab's WebViewClient. */
    private val hangHandlers = ConcurrentHashMap<String, (String) -> Unit>()

    fun setHangHandler(tabId: String, handler: (String) -> Unit) {
        hangHandlers[tabId] = handler
    }

    /** Currently visible tab id (for keeping ProxyController synced on tab switches). */
    @Volatile
    private var currentActiveTabId: String? = null

    fun init(ctx: Context, p: Prefs) {
        prefs = p
        val mgr = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        cm = mgr
        try {
            mgr.activeNetwork?.let { n ->
                defaultNetworkId = n
                defaultTransport = transportOf(mgr.getNetworkCapabilities(n))
            }
            mgr.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = mgr.getNetworkCapabilities(network)
                    onDefaultChanged(network, transportOf(caps))
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    onDefaultChanged(network, transportOf(caps))
                }

                override fun onLost(network: Network) {
                    if (network == defaultNetworkId) {
                        onDefaultChanged(null, null)
                    }
                }
            })
        } catch (_: Exception) {}
    }

    fun isEnabled(): Boolean = prefs?.networkFallback == true

    fun activeTransportFor(tabId: String): FallbackTransport? = _tabTransports.value[tabId]

    fun hasAttempted(tabId: String, url: String): Boolean = attemptedUrl[tabId] == url

    fun markAttempted(tabId: String, url: String) {
        attemptedUrl[tabId] = url
    }

    fun clearAttempted(tabId: String) {
        attemptedUrl.remove(tabId)
    }

    private fun applyTimer(tabId: String, d: TimerDecision) {
        when (d.action) {
            TimerAction.START -> {
                cancelHangTimer(tabId)
                val gen = d.generation
                val r = Runnable {
                    hangRunnables.remove(tabId)
                    val t = tracker(tabId)
                    if (!t.timerStillValid(gen)) return@Runnable
                    val u = t.url ?: return@Runnable
                    hangHandlers[tabId]?.invoke(u)
                }
                hangRunnables[tabId] = r
                main.postDelayed(r, NetworkFallbackPolicy.HANG_TIMEOUT_MS)
            }
            TimerAction.CANCEL -> cancelHangTimer(tabId)
            TimerAction.KEEP, TimerAction.NONE -> {}
        }
    }

    private fun hangAllowed(tabId: String): Boolean =
        isEnabled() && _tabTransports.value[tabId] == null

    /** Item 219: the app is loading [url] in this tab (address bar, new tab, explicit loadUrl). */
    fun onAppLoad(tabId: String, url: String) {
        val d = tracker(tabId).onAppLoad(url)
        if (d.action == TimerAction.START && !hangAllowed(tabId)) {
            cancelHangTimer(tabId)
            return
        }
        applyTimer(tabId, d)
    }

    /** Item 219: a main-frame request started. Call on the main thread. */
    fun onMainFrameRequest(tabId: String, url: String, blocked: Boolean) {
        val d = tracker(tabId).onMainFrameRequest(url, blocked)
        if (d.action == TimerAction.START && !hangAllowed(tabId)) {
            cancelHangTimer(tabId)
            return
        }
        applyTimer(tabId, d)
    }

    /** onPageStarted / onPageCommitVisible: the server answered. */
    fun onCommitted(tabId: String, url: String?) {
        applyTimer(tabId, tracker(tabId).onCommitted(url))
    }

    fun onDownloadStarted(tabId: String) {
        applyTimer(tabId, tracker(tabId).onDownloadStarted())
    }

    fun onMainFrameError(tabId: String) {
        applyTimer(tabId, tracker(tabId).onMainFrameError())
    }

    fun onPageFinished(tabId: String, url: String?): FinishKind {
        val kind = tracker(tabId).onFinished(url)
        if (kind == FinishKind.STOPPED_BEFORE_RESPONSE) cancelHangTimer(tabId)
        return kind
    }

    fun beginFallback(tabId: String, url: String, stopFailedLoad: Boolean) {
        cancelHangTimer(tabId)
        tracker(tabId).beginFallback(url, stopFailedLoad)
    }

    fun fallbackUnavailable(tabId: String) {
        tracker(tabId).fallbackUnavailable()
    }

    fun onFallbackFailed(tabId: String) {
        tracker(tabId).onFallbackFailed()
    }

    fun shouldCacheFallbackSuccess(tabId: String): Boolean = tracker(tabId).shouldCacheFallbackSuccess()

    /** True when the normal-network load answered after fallback was decided but before the switch. */
    fun answeredWhilePreparing(tabId: String): Boolean {
        val t = tracker(tabId)
        return t.fallbackActive && t.responded && !t.fallbackIssued()
    }

    fun isFallbackActive(tabId: String): Boolean = tracker(tabId).fallbackActive

    fun cancelHangTimer(tabId: String) {
        hangRunnables.remove(tabId)?.let { main.removeCallbacks(it) }
    }

    fun setPendingNotice(tabId: String, transport: FallbackTransport) {
        pendingNotices[tabId] = transport
    }

    fun consumePendingNotice(tabId: String): FallbackTransport? = pendingNotices.remove(tabId)

    fun setTabTransport(tabId: String, transport: FallbackTransport?) {
        // Updated immediately on the main thread so callbacks that follow see the new value.
        val update = {
            val cur = _tabTransports.value
            if (cur[tabId] != transport) {
                val next = HashMap(cur)
                if (transport == null) next.remove(tabId) else next[tabId] = transport
                _tabTransports.value = next
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) update() else main.post { update() }
    }

    /** Called when the user toggles the Settings switch. */
    fun onSettingChanged(enabled: Boolean) {
        if (!enabled) {
            main.post { resetAll(clearCache = true) }
        }
    }

    /** Called when a tab becomes the visible active tab in BrowserActivity. */
    fun syncProxyForActiveTab(tabId: String) {
        currentActiveTabId = tabId
        val tr = _tabTransports.value[tabId]
        if (tr != null && isEnabled() && tr != defaultTransport) {
            activateFor(tr) { ok ->
                if (!ok && currentActiveTabId == tabId) {
                    setTabTransport(tabId, null)
                }
            }
        } else {
            deactivateProxy(stopServer = _tabTransports.value.isEmpty())
        }
    }

    /** Called when a tab is closed. */
    fun onTabClosed(tabId: String) {
        cancelHangTimer(tabId)
        pendingNotices.remove(tabId)
        attemptedUrl.remove(tabId)
        trackers.remove(tabId)
        hangHandlers.remove(tabId)
        setTabTransport(tabId, null)
        main.post {
            if (_tabTransports.value.isEmpty()) {
                deactivateProxy(stopServer = true)
                releaseAlternateNetwork()
            }
        }
    }

    /**
     * Ensures the alternate transport is acquired, starts the loopback proxy bound to it,
     * and applies WebView's ProxyController override. Invokes onReady on the main thread.
     */
    fun activateFor(transport: FallbackTransport, onReady: (Boolean) -> Unit) {
        if (!isEnabled() || !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            main.post { onReady(false) }
            return
        }
        acquireAlternateNetwork(transport) { net ->
            if (net == null) {
                onReady(false)
                return@acquireAlternateNetwork
            }
            val listenPort = ensureProxyFor(transport, net)
            if (listenPort <= 0) {
                onReady(false)
                return@acquireAlternateNetwork
            }
            if (proxyOverridePort == listenPort) {
                onReady(true)
                return@acquireAlternateNetwork
            }
            try {
                val cfg = ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:$listenPort")
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("<local>")
                    .build()
                ProxyController.getInstance().setProxyOverride(cfg, mainExecutor) {
                    proxyOverridePort = listenPort
                    onReady(true)
                }
            } catch (_: Exception) {
                onReady(false)
            }
        }
    }

    /** Clears WebView's ProxyController override so subsequent loads use the default network. */
    fun deactivateProxy(stopServer: Boolean = false, onDone: (() -> Unit)? = null) {
        main.post {
            val finish = {
                if (stopServer) {
                    proxy?.stop()
                    proxy = null
                    proxyTransport = null
                }
                onDone?.invoke()
            }
            if (proxyOverridePort < 0 || !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                proxyOverridePort = -1
                finish()
                return@post
            }
            proxyOverridePort = -1
            try {
                ProxyController.getInstance().clearProxyOverride(mainExecutor) { finish() }
            } catch (_: Exception) {
                finish()
            }
        }
    }

    /** Prepares the right network before a fresh top-level navigation (e.g. address bar / bookmark). */
    fun prepareForNavigation(tabId: String, url: String, onReady: () -> Unit) {
        if (!isEnabled() || !NetworkFallbackPolicy.isHttpUrl(url)) {
            val wasFallback = _tabTransports.value[tabId] != null
            if (wasFallback) {
                setTabTransport(tabId, null)
                deactivateProxy(stopServer = false, onDone = onReady)
            } else {
                onReady()
            }
            return
        }
        val cached = hostCache.lookup(url)
        val def = defaultTransport
        if (cached != null && def != null && cached != def) {
            setTabTransport(tabId, cached)
            activateFor(cached) { ok ->
                if (!ok) setTabTransport(tabId, null)
                onReady()
            }
        } else if (_tabTransports.value[tabId] != null) {
            setTabTransport(tabId, null)
            deactivateProxy(stopServer = false, onDone = onReady)
        } else {
            onReady()
        }
    }

    private fun onDefaultChanged(network: Network?, transport: FallbackTransport?) {
        val changed = network != defaultNetworkId || transport != defaultTransport
        defaultNetworkId = network
        defaultTransport = transport
        if (changed) {
            main.post { resetAll(clearCache = true) }
        }
    }

    private fun resetAll(clearCache: Boolean) {
        if (clearCache) hostCache.clear()
        pendingNotices.clear()
        attemptedUrl.clear()
        trackers.values.forEach { it.reset() }
        hangRunnables.values.forEach { main.removeCallbacks(it) }
        hangRunnables.clear()
        _tabTransports.value = emptyMap()
        deactivateProxy(stopServer = true)
        releaseAlternateNetwork()
    }

    private fun ensureProxyFor(transport: FallbackTransport, net: Network): Int {
        val existing = proxy
        if (existing != null && proxyTransport == transport && existing.port > 0) {
            return existing.port
        }
        existing?.stop()
        val next = LoopbackNetworkProxy { host, port -> dialOnNetwork(net, host, port) }
        val p = try {
            next.start()
        } catch (_: Exception) {
            -1
        }
        if (p > 0) {
            proxy = next
            proxyTransport = transport
        }
        return p
    }

    private fun dialOnNetwork(net: Network, host: String, port: Int): Socket {
        val addrs = net.getAllByName(host)
        if (addrs.isEmpty()) throw IOException("No addresses for $host")
        var lastErr: Exception? = null
        for (addr in addrs) {
            val s = net.socketFactory.createSocket()
            try {
                s.connect(InetSocketAddress(addr, port), DIAL_TIMEOUT_MS)
                return s
            } catch (e: Exception) {
                lastErr = e
                try { s.close() } catch (_: Exception) {}
            }
        }
        throw lastErr ?: IOException("Failed to connect to $host:$port")
    }

    private fun acquireAlternateNetwork(transport: FallbackTransport, cb: (Network?) -> Unit) {
        main.post {
            val mgr = cm
            if (mgr == null) {
                cb(null)
                return@post
            }
            if (altTransport == transport && altNetwork != null) {
                cb(altNetwork)
                return@post
            }
            if (altTransport != transport) {
                releaseAlternateNetwork()
            }
            pendingWaiters.add(cb)
            if (requestingAlt) return@post

            requestingAlt = true
            altTransport = transport
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addTransportType(
                    when (transport) {
                        FallbackTransport.CELLULAR -> NetworkCapabilities.TRANSPORT_CELLULAR
                        FallbackTransport.WIFI -> NetworkCapabilities.TRANSPORT_WIFI
                    },
                )
                .build()

            val netCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    main.post {
                        if (altCallback === this) {
                            altNetwork = network
                            requestingAlt = false
                            val waiters = pendingWaiters.toList()
                            pendingWaiters.clear()
                            waiters.forEach { it(network) }
                        }
                    }
                }

                override fun onUnavailable() {
                    main.post {
                        if (altCallback === this) {
                            altNetwork = null
                            altCallback = null
                            altTransport = null
                            requestingAlt = false
                            val waiters = pendingWaiters.toList()
                            pendingWaiters.clear()
                            waiters.forEach { it(null) }
                        }
                    }
                }

                override fun onLost(network: Network) {
                    main.post {
                        if (altCallback === this && altNetwork == network) {
                            altNetwork = null
                            // Alternate network disappeared: drop active fallback tabs cleanly.
                            resetAll(clearCache = true)
                        }
                    }
                }
            }
            altCallback = netCb
            try {
                mgr.requestNetwork(req, netCb, REQUEST_TIMEOUT_MS)
            } catch (_: Exception) {
                // Missing CHANGE_NETWORK_STATE or OEM restriction: fail gracefully.
                altCallback = null
                altTransport = null
                altNetwork = null
                requestingAlt = false
                val waiters = pendingWaiters.toList()
                pendingWaiters.clear()
                waiters.forEach { it(null) }
            }
        }
    }

    private fun releaseAlternateNetwork() {
        val mgr = cm
        val cb = altCallback
        altCallback = null
        altTransport = null
        altNetwork = null
        requestingAlt = false
        val waiters = pendingWaiters.toList()
        pendingWaiters.clear()
        waiters.forEach { it(null) }
        if (mgr != null && cb != null) {
            try { mgr.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
    }

    private fun transportOf(caps: NetworkCapabilities?): FallbackTransport? {
        if (caps == null) return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> FallbackTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> FallbackTransport.CELLULAR
            else -> null
        }
    }
}
