package com.shekh.bddm.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.AdBlocker
import com.shekh.bddm.data.AppLinkOutcome
import com.shekh.bddm.data.AppLinks
import com.shekh.bddm.data.AuthFlow
import com.shekh.bddm.data.BrowserAuth
import com.shekh.bddm.data.DetectedMedia
import com.shekh.bddm.data.DownloadTabPolicy
import com.shekh.bddm.data.FilterEngine
import com.shekh.bddm.data.MediaClassifier
import com.shekh.bddm.data.MediaDetector
import com.shekh.bddm.data.MediaKind
import com.shekh.bddm.data.OpenPolicy
import com.shekh.bddm.data.PageFiles
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.PendingQueue
import com.shekh.bddm.data.TabState
import com.shekh.bddm.data.YtDlp
import com.shekh.bddm.data.formatBytes
import com.shekh.bddm.data.TabThumbs
import com.shekh.bddm.data.DesktopSite
import com.shekh.bddm.data.FallbackTransport
import com.shekh.bddm.data.NetworkFallbackPolicy

/**
 * Keeps one WebView per tab so switching back (for example after a download
 * popup closes) does not reload the page, wipe a form, or lose scroll position.
 */
class TabWebViews {
    private val views = LinkedHashMap<String, WebView>()

    companion object {
        /** Item 199: when the user last tapped something that navigated each tab (elapsedRealtime, ms). */
        private val lastGesture = java.util.concurrent.ConcurrentHashMap<String, Long>()
        fun markGesture(tabId: String) { lastGesture[tabId] = android.os.SystemClock.elapsedRealtime() }
        fun msSinceGesture(tabId: String): Long =
            lastGesture[tabId]?.let { android.os.SystemClock.elapsedRealtime() - it } ?: -1
        /** One tap opens at most one app, so a page cannot keep relaunching apps from the same tap. */
        fun consumeGesture(tabId: String) { lastGesture.remove(tabId) }
    }

    fun get(id: String): WebView? = views[id]

    fun obtain(act: BrowserActivity, context: android.content.Context, tabId: String, loadUrl: Boolean, url: String = ""): WebView {
        views[tabId]?.let { return it }
        val wv = createBrowserWebView(act, context, tabId)
        views[tabId] = wv
        if (loadUrl) {
            val target = url.ifBlank { "about:blank" }
            BrowserNetworkFallback.prepareForNavigation(tabId, target) {
                act.trustedLoad = true
                BrowserNetworkFallback.onAppLoad(tabId, target)
                wv.loadUrl(target)
            }
        }
        return wv
    }

    fun remove(id: String) {
        lastGesture.remove(id)
        TelegramDownloads.unregister(id)
        BrowserNetworkFallback.onTabClosed(id)
        val wv = views.remove(id) ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        try {
            wv.stopLoading()
            wv.webChromeClient = null
            wv.destroy()
        } catch (_: Exception) {}
    }

    fun clear() {
        views.keys.toList().forEach { remove(it) }
    }
}

/** Live UI hooks. BrowserRoot replaces these on every composition so WebViews stay current. */
class BrowserUi {
    var setAddress: (String) -> Unit = {}
    var setBlocked: (Int) -> Unit = {}
    var snack: (String) -> Unit = {}
    var considerOpen: (fromTabId: String, url: String) -> Unit = { _, _ -> }
    var onDownload: (tabId: String) -> Unit = {}
    var onPopupCreated: (childTabId: String) -> Unit = {}
    var onFullscreen: () -> Unit = {}
    var onHistoryChanged: () -> Unit = {}
    /** Items 171 / 172: a long press landed on an image and/or a link. */
    var onLongPress: (LongPressTarget) -> Unit = {}
    /** Item 124: page-load progress (0-100) of a tab. */
    var setProgress: (tabId: String, progress: Int) -> Unit = { _, _ -> }
    /** Item 195: a popup tab called window.close(); close it and show the page that opened it. */
    var onCloseWindow: (tabId: String) -> Unit = {}
}

@SuppressLint("SetJavaScriptEnabled")
private fun createBrowserWebView(act: BrowserActivity, context: android.content.Context, tabId: String): WebView {
    val store = act.store
    val prefs = BDDMApp.instance.prefs
    val ad = BDDMApp.instance.adBlocker
    fun tab(): TabState? = store.tabs.find { it.id == tabId }
    fun current(): Boolean = store.tabs.getOrNull(store.currentIndex())?.id == tabId
    return WebView(context).apply {
        val owner = this
        // Item 208: Telegram Web tabs can read their own stream videos for BDDM.
        TelegramDownloads.register(tabId, this)
        addJavascriptInterface(TelegramDownloads.Bridge(), TelegramDownloads.BRIDGE_NAME)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.loadsImagesAutomatically = true
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.userAgentString = FilterEngine.chromeLikeUa(settings.userAgentString)
        BrowserAuth.userAgent = settings.userAgentString
        // Item 205: respect the page viewport (or use a wide one when the page has none) and fit wide
        // pages to the screen; pinch to zoom in/out, without the old on-screen zoom buttons.
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        // Item 206: per-tab "Desktop site".
        val mobileUa = settings.userAgentString
        DesktopMode.rememberMobileUa(this, mobileUa)
        if (tab()?.desktopMode == true) settings.userAgentString = DesktopSite.uaFor(mobileUa, true)
        addJavascriptInterface(DesktopMode.Bridge { tab()?.desktopMode == true }, DesktopSite.BRIDGE_NAME)
        val desktopStart = DesktopMode.installDocumentStart(this)
        // Item 207: built-in page translator.
        addJavascriptInterface(PageTranslator.Bridge(tabId) { owner }, PageTranslator.BRIDGE_NAME)
        val translateStart = PageTranslator.installDocumentStart(this)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        cookie(tab()?.incognito == true)
        addJavascriptInterface(
            DetectBridge(tabId, { tab()?.url ?: "" }, { tab()?.title ?: "" }, { u -> ad.isAdUrl(u, AdBlocker.hostOf(tab()?.url ?: "") ?: "") }),
            MediaHooks.BRIDGE_NAME,
        )
        val docStart = MediaHooks.installDocumentStart(this)
        // Item 126: lets pull-to-refresh know when the page scrolls by itself.
        addJavascriptInterface(PullHooks.Bridge(), PullHooks.BRIDGE_NAME)
        val pullStart = PullHooks.install(this)
        // Item 185: files a page builds inside itself (blob: / data: links) are read by the page and handed to the app.
        addJavascriptInterface(
            BlobDownloads.Bridge { u, name ->
                // Item 200: a blob:/data: file the page opened in a new tab is saved from this page.
                BlobDownloads.fromPage(act, this, u, PageFiles.dispositionFor(name), null)
            },
            BlobDownloads.BRIDGE_NAME,
        )
        // Item 200: a page's window.print() opens Android's print dialog (with "Save as PDF").
        addJavascriptInterface(PrintHooks.Bridge(act, tabId) { owner }, PrintHooks.BRIDGE_NAME)
        val printStart = PrintHooks.installDocumentStart(this)
        // Item 203: report the size of the video going fullscreen (vertical videos stay portrait).
        addJavascriptInterface(FullscreenVideoHooks.Bridge(onReport = { wv, size -> act.onFullscreenVideoSize(wv, size) }) { owner }, FullscreenVideoHooks.BRIDGE_NAME)
        val fsSizeStart = FullscreenVideoHooks.installDocumentStart(this)
        val dataFileSaved = HashSet<String>()
        val blobStart = BlobDownloads.installDocumentStart(this)
        // Items 171 / 172: long-press menu for images and links.
        LongPressSupport.attach(this, act, tabId)
        setDownloadListener { dUrl, dUa, disposition, mime, length ->
            // Item 219: a download is not a page that hangs, so never switch networks for it.
            BrowserNetworkFallback.onDownloadStarted(tabId)
            if (BlobDownloads.isPageFile(dUrl)) {
                // Item 185: the file only exists inside the page, so the page reads it and gives it to the app.
                // Item 200: a popup tab that only existed to get this file is closed once the save ends.
                val pt = tab()
                val emptyPopup = pt != null && pt.openedAsPopup && pt.openerId != null && !pt.hasRealContent
                BlobDownloads.fromPage(act, this, dUrl, disposition, mime) {
                    if (emptyPopup) act.ui.onCloseWindow(tabId)
                }
                return@setDownloadListener
            }
            val t = tab()
            if (t != null) {
                t.mainFrameBecameDownload = true
                // The main document itself was the file, not a page the user was reading.
                val page = url ?: t.url
                if (t.openedAsPopup && !t.userNavigated &&
                    (DownloadTabPolicy.isBlankUrl(page) || page == dUrl || DownloadTabPolicy.isLikelyDownloadUrl(page))
                ) {
                    t.hasRealContent = false
                }
            }
            val name = URLUtil.guessFileName(dUrl, disposition, mime)
            val headers = HashMap<String, String>()
            if (!dUa.isNullOrBlank()) headers["User-Agent"] = FilterEngine.chromeLikeUa(DesktopSite.downloadUa(dUa, mobileUa))
            try { CookieManager.getInstance().getCookie(dUrl)?.let { if (it.isNotBlank()) headers["Cookie"] = it } } catch (_: Throwable) {}
            val host = AdBlocker.hostOf(dUrl) ?: ""
            val referer = t?.url?.takeIf { it.startsWith("http") && !DownloadTabPolicy.isLikelyDownloadUrl(it) }
                ?: t?.openerId?.let { oid -> store.tabs.find { it.id == oid }?.url }?.takeIf { it.startsWith("http") }
                ?: ""
            PendingQueue.add(
                PendingDownload(
                    url = dUrl,
                    title = name,
                    subtitle = listOfNotNull(host.ifBlank { null }, if (length > 0) formatBytes(length) else null, mime?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    kind = PendingDownload.Kind.File,
                    referer = referer,
                    fileName = name,
                    size = length,
                    headers = headers,
                    sourceTabId = tabId,
                )
            )
            act.ui.onDownload(tabId)
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val pageHost = AdBlocker.hostOf(tab()?.url ?: "") ?: request.url.host ?: ""
                val blockedResp = ad.intercept(request, pageHost)
                // Item 219: a main-frame request starts here, before the server answers (onPageStarted only
                // comes after the navigation commits). Redirect hops are not reported again, so the timer
                // keeps running across redirects. Called on a background thread, so post to the main thread.
                if (request.isForMainFrame) {
                    val reqUrl = request.url?.toString()
                    if (reqUrl != null) {
                        val blocked = blockedResp != null
                        owner.post {
                            BrowserNetworkFallback.onMainFrameRequest(tabId, reqUrl, blocked)
                        }
                    }
                }
                if (blockedResp != null) return blockedResp
                try { recordRequest(tabId, request, pageHost, ad, tab()?.url ?: "") } catch (_: Throwable) {}
                return null
            }
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                view?.post { act.ui.onHistoryChanged() }
                val t = tab() ?: return
                if (url == null || !url.startsWith("http") || isReload) return
                if (url.substringBefore('#') == t.url.substringBefore('#')) return
                t.url = url
                if (current()) act.ui.setAddress(url)
                if (t.hasRealContent) t.userNavigated = true
                MediaDetector.clear(tabId)
                MediaDetector.pageStarted(tabId, url)
                view?.evaluateJavascript("window.__bddmReset && window.__bddmReset();", null)
                if (YtDlp.isSitePage(url) && MediaClassifier.isWatchPage(url)) {
                    MediaDetector.add(tabId, DetectedMedia(url, MediaKind.PAGE, MediaClassifier.titleFor(url, view?.title ?: ""), url, "spa"))
                }
                view?.postDelayed({ MediaHooks.rescan(view) }, 1200)
            }
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                // Item 199: a popup tab's first page does not always pass through shouldOverrideUrlLoading, so a
                // deep-link service link (reddit.onelink.me) is caught here too, before its 301 to the Play Store.
                if (url != null && AppLinks.isDeepLinkHost(url) &&
                    handOffDeepLink(url, TabWebViews.msSinceGesture(tabId) in 0..AppLinks.GESTURE_WINDOW_MS)
                ) {
                    view?.stopLoading()
                    view?.post { closeIfEmptyPopup() }
                    return
                }
                view?.post { act.ui.onHistoryChanged() }
                ad.resetPageCount()
                TelegramDownloads.pageStarted(tabId)
                if (current()) act.ui.setBlocked(0)
                val t = tab() ?: return
                // Item 177: the page changed. Some navigations never show up as a main-frame request, and the
                // address is already the new one when doUpdateVisitedHistory runs, so clear old-page items here.
                if (url != null && url.startsWith("http")) MediaDetector.pageStarted(tabId, url)
                if (url != null && url.startsWith("http")) {
                    t.url = url
                    if (current()) act.ui.setAddress(url)
                }
                if (!docStart) MediaHooks.inject(view)
                if (!pullStart) PullHooks.inject(view)
                if (!blobStart) BlobDownloads.inject(view)
                if (!printStart) PrintHooks.inject(view)
                if (!fsSizeStart) FullscreenVideoHooks.inject(view)
                if (!desktopStart) DesktopMode.inject(view)
                if (!translateStart) PageTranslator.inject(view)
                // Item 207: a new page starts untranslated.
                PageTranslator.forget(tabId)
                FullscreenVideoHooks.clear(view)
                // Item 200: a tab whose main document is a data: PDF that WebView cannot show.
                if (url != null && PageFiles.isDataFile(url) && !dataFileSaved.contains(url)) {
                    dataFileSaved.add(url)
                    val v = view
                    v?.post { BlobDownloads.fromPage(act, v, url, null, PageFiles.dataMime(url)) { closeIfEmptyPopup() } }
                }
                if (current()) act.ui.setProgress(tabId, 5)
                // Item 219: onPageStarted means the navigation committed, i.e. the server answered.
                BrowserNetworkFallback.onCommitted(tabId, url)
            }
            init {
                // Item 219: the hang timer now starts when the main-frame request starts.
                BrowserNetworkFallback.setHangHandler(tabId) { hung -> onHang(hung) }
            }
            private fun onHang(url: String) {
                val alt = NetworkFallbackPolicy.shouldTriggerHangFallback(
                    enabled = BrowserNetworkFallback.isEnabled(),
                    url = url,
                    progress = 0,
                    committedVisible = false,
                    alreadyTriedForLoad = BrowserNetworkFallback.hasAttempted(tabId, url),
                    defaultTransport = BrowserNetworkFallback.defaultTransport,
                ) ?: return
                if (BrowserNetworkFallback.activeTransportFor(tabId) != null) return
                triggerFallback(owner, url, alt, stopFirst = true)
            }
            private fun triggerFallback(view: WebView?, url: String, alt: FallbackTransport, stopFirst: Boolean) {
                if (view == null) return
                BrowserNetworkFallback.cancelHangTimer(tabId)
                BrowserNetworkFallback.markAttempted(tabId, url)
                BrowserNetworkFallback.beginFallback(tabId, url, stopFailedLoad = stopFirst)
                // Item 219: for a hang, keep the original load running until the other network is ready,
                // so a page that answers meanwhile is not thrown away and a failed switch leaves it alone.
                BrowserNetworkFallback.activateFor(alt) { ok ->
                    if (!ok) {
                        BrowserNetworkFallback.fallbackUnavailable(tabId)
                        BrowserNetworkFallback.setTabTransport(tabId, null)
                        if (current()) {
                            act.ui.snack(
                                if (alt == FallbackTransport.CELLULAR) "Couldn't switch to mobile data"
                                else "Couldn't switch to Wi-Fi"
                            )
                        }
                        return@activateFor
                    }
                    if (stopFirst && BrowserNetworkFallback.answeredWhilePreparing(tabId)) {
                        // The page answered over the normal network while the other one was being prepared.
                        BrowserNetworkFallback.fallbackUnavailable(tabId)
                        return@activateFor
                    }
                    BrowserNetworkFallback.setTabTransport(tabId, alt)
                    if (stopFirst) {
                        try { view.stopLoading() } catch (_: Exception) {}
                    }
                    BrowserNetworkFallback.setPendingNotice(tabId, alt)
                    BrowserNetworkFallback.onAppLoad(tabId, url)
                    act.trustedLoad = true
                    view.loadUrl(url)
                }
            }
            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                BrowserNetworkFallback.onCommitted(tabId, url)
                val noticeTransport = BrowserNetworkFallback.consumePendingNotice(tabId)
                if (noticeTransport != null) {
                    BrowserNetworkFallback.hostCache.remember(url ?: tab()?.url, noticeTransport)
                    if (current()) act.ui.snack(noticeTransport.openedNotice())
                }
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return
                val u = request.url?.toString() ?: return
                val code = error?.errorCode ?: return
                BrowserNetworkFallback.onMainFrameError(tabId)
                // If this load was already running over the fallback network and still failed,
                // stop cleanly so we never loop and don't leave a stale fallback indicator up.
                if (BrowserNetworkFallback.activeTransportFor(tabId) != null) {
                    BrowserNetworkFallback.consumePendingNotice(tabId)
                    BrowserNetworkFallback.hostCache.forget(u)
                    BrowserNetworkFallback.onFallbackFailed(tabId)
                    BrowserNetworkFallback.setTabTransport(tabId, null)
                    BrowserNetworkFallback.deactivateProxy(stopServer = false)
                    return
                }
                val alt = NetworkFallbackPolicy.shouldTriggerFallback(
                    enabled = BrowserNetworkFallback.isEnabled(),
                    isMainFrame = true,
                    url = u,
                    errorCode = code,
                    alreadyTriedForLoad = BrowserNetworkFallback.hasAttempted(tabId, u),
                    defaultTransport = BrowserNetworkFallback.defaultTransport,
                ) ?: return
                triggerFallback(view, u, alt, stopFirst = false)
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                // Item 219: a late finish of an aborted older load, or of the load that was stopped to
                // retry on the other network, must not cancel the new timer or count as fallback success.
                val finishKind = BrowserNetworkFallback.onPageFinished(tabId, url)
                val activeFallback = BrowserNetworkFallback.activeTransportFor(tabId)
                if (finishKind == com.shekh.bddm.data.FinishKind.FINISHED &&
                    BrowserNetworkFallback.shouldCacheFallbackSuccess(tabId) &&
                    activeFallback != null && url != null && NetworkFallbackPolicy.isHttpUrl(url)
                ) {
                    BrowserNetworkFallback.hostCache.remember(url, activeFallback)
                    val pendingNotice = BrowserNetworkFallback.consumePendingNotice(tabId)
                    if (pendingNotice != null && current()) {
                        act.ui.snack(pendingNotice.openedNotice())
                    }
                }
                view?.post { act.ui.onHistoryChanged() }
                act.trustedLoad = false
                val t = tab() ?: return
                t.blocked = ad.blockedOnPage.get()
                if (current()) act.ui.setBlocked(t.blocked)
                if (url != null && url.startsWith("http")) {
                    t.title = view?.title ?: url
                    t.url = url
                    if (current()) act.ui.setAddress(url)
                    store.touch(t)
                    if (!t.incognito) store.addHistory(t.title, url)
                    if (!t.mainFrameBecameDownload &&
                        !DownloadTabPolicy.isBlankUrl(url) &&
                        !DownloadTabPolicy.isLikelyDownloadUrl(url)
                    ) {
                        t.hasRealContent = true
                    }
                }
                MediaHooks.inject(view)
                MediaHooks.rescan(view)
                PullHooks.inject(view)
                BlobDownloads.inject(view)
                PrintHooks.inject(view)
                FullscreenVideoHooks.inject(view)
                DesktopMode.inject(view)
                PageTranslator.inject(view)
                if (current()) {
                    act.ui.setProgress(tabId, 100)
                    act.refreshLayout?.isRefreshing = false
                }
                MediaDetector.updateTitle(tabId, t.title)
                view?.postDelayed({
                    val bmp = view.let { TabThumbs.capture(it) }
                    if (bmp != null) TabThumbs.saveThumb(act, tabId, bmp)
                }, 400)
            }
            private fun openAppLink(view: WebView?, link: com.shekh.bddm.data.AppLink) {
                when (val r = AppLinkLauncher.launch(act, link)) {
                    is AppLinkOutcome.LoadPage -> { act.trustedLoad = true; BrowserNetworkFallback.onAppLoad(tabId, r.url); view?.loadUrl(r.url) }
                    is AppLinkOutcome.PlayStoreWeb -> { act.trustedLoad = true; BrowserNetworkFallback.onAppLoad(tabId, r.url); view?.loadUrl(r.url) }
                    is AppLinkOutcome.Launched, is AppLinkOutcome.PlayStoreApp -> { TabWebViews.consumeGesture(tabId); closeIfEmptyPopup() }
                    else -> {}
                }
            }
            /** Item 199: a popup tab that only existed to reach an app (it never showed a page) is closed again. */
            private fun closeIfEmptyPopup() {
                val t = tab() ?: return
                if (t.openedAsPopup && t.openerId != null && !t.hasRealContent) act.ui.onCloseWindow(tabId)
            }
            private fun mayOpenApp(request: WebResourceRequest?): Boolean = AppLinks.mayLaunch(
                request?.hasGesture() == true, request?.isRedirect == true, request?.isForMainFrame == true,
                TabWebViews.msSinceGesture(tabId),
            )
            /**
             * Item 199: an https link of a deep-link service (reddit.onelink.me, *.app.link, *.page.link, ...) is
             * handed to the installed app that claims it, the way Chrome does. Returns true when an app took it.
             */
            private fun handOffDeepLink(u: String, allowed: Boolean): Boolean {
                if (!allowed) return false
                val link = AppLinks.webAppLink(u) ?: return false
                if (AppLinkLauncher.launch(act, link) != AppLinkOutcome.Launched) return false
                TabWebViews.consumeGesture(tabId)
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                // Item 200: a main-frame data: PDF (or other file) that WebView cannot show is saved instead.
                if (request?.isForMainFrame == true && PageFiles.isDataFile(u)) {
                    val v = view
                    if (dataFileSaved.add(u)) v?.post {
                        BlobDownloads.fromPage(act, v, u, null, PageFiles.dataMime(u)) { closeIfEmptyPopup() }
                    }
                    return true
                }
                if (u.startsWith("blob:") || u.startsWith("data:") ||
                    u.startsWith("about:") || u.startsWith("javascript:")) return false
                if (!u.startsWith("http")) {
                    // Item 197: hand app links ("Open in app", intent://, custom schemes) to the installed app instead
                    // of swallowing them, which made pages fall back to the Play Store. Everything else is still dropped.
                    // Item 199: also allowed when the page hands over by script shortly after the tap that opened it.
                    val link = AppLinks.parse(u, act.packageName)
                    if (link != null && mayOpenApp(request)) {
                        view?.post { openAppLink(view, link) }
                    }
                    return true
                }
                if (request?.isForMainFrame != true) return false
                if (request?.hasGesture() == true) TabWebViews.markGesture(tabId)
                if (AppLinks.isDeepLinkHost(u) && handOffDeepLink(u, mayOpenApp(request))) {
                    view?.post { closeIfEmptyPopup() }
                    return true
                }
                if (act.trustedLoad) return false
                val t = tab() ?: return false
                // Item 195: sign-in hops (site -> Google/Apple/Firebase handler -> back) stay in this tab, so the
                // handler finds the sessionStorage state it saved and the popup can still reach its opener.
                if (AuthFlow.movesToNewTab(t.url, u)) {
                    view?.post { act.ui.considerOpen(tabId, u) }
                    return true
                }
                // Item 218: staying in this tab — when following a link to a different site, switch back to
                // the normal network unless the destination is remembered as needing fallback; and if it IS
                // remembered, activate fallback up front so navigating that site doesn't fail on every click.
                if (request?.isRedirect != true && BrowserNetworkFallback.isEnabled()) {
                    val curFallback = BrowserNetworkFallback.activeTransportFor(tabId)
                    val cached = BrowserNetworkFallback.hostCache.lookup(u)
                    val def = BrowserNetworkFallback.defaultTransport
                    if (curFallback != null && !NetworkFallbackPolicy.isSameSite(t.url, u) && cached == null) {
                        BrowserNetworkFallback.clearAttempted(tabId)
                        BrowserNetworkFallback.setTabTransport(tabId, null)
                        BrowserNetworkFallback.deactivateProxy(stopServer = false) {
                            act.trustedLoad = true
                            BrowserNetworkFallback.onAppLoad(tabId, u)
                            view?.loadUrl(u)
                        }
                        return true
                    } else if (curFallback == null && cached != null && def != null && cached != def) {
                        BrowserNetworkFallback.setTabTransport(tabId, cached)
                        BrowserNetworkFallback.activateFor(cached) { ok ->
                            if (!ok) BrowserNetworkFallback.setTabTransport(tabId, null)
                            act.trustedLoad = true
                            BrowserNetworkFallback.onAppLoad(tabId, u)
                            view?.loadUrl(u)
                        }
                        return true
                    }
                }
                return false
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                if (prefs.blockPopups && !isUserGesture) return false
                if (resultMsg == null) return false
                val parent = tab()
                val child = store.addTab(
                    incognito = parent?.incognito == true,
                    url = "",
                    openerId = tabId,
                    openedAsPopup = true,
                )
                val childWv = act.tabViews.obtain(act, act, child.id, loadUrl = false)
                // Item 199: the tap that opened the popup may let its page hand over to an app.
                if (isUserGesture) TabWebViews.markGesture(child.id)
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                transport.webView = childWv
                resultMsg.sendToTarget()
                view?.post { act.ui.onPopupCreated(child.id) }
                return true
            }
            // Item 195: a page closes its own popup with window.close() (Firebase/Google sign-in does this when done).
            override fun onCloseWindow(window: WebView?) {
                val t = tab() ?: return
                if (!t.openedAsPopup || t.openerId == null) return
                window?.post { act.ui.onCloseWindow(tabId) }
            }
            // Item 169: let websites open the system file/photo picker for uploads.
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean = act.fileChooser.show(filePathCallback, fileChooserParams)

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                // Item 219: progress is not used as a "server answered" signal; onPageStarted and
                // onPageCommitVisible are, and they only arrive once the navigation commits.
                if (current()) {
                    act.ui.setProgress(tabId, newProgress)
                    if (newProgress >= 100) act.refreshLayout?.isRefreshing = false
                }
            }
            override fun onReceivedTitle(view: WebView?, title: String?) {
                val t = tab() ?: return
                if (!title.isNullOrBlank()) {
                    t.title = title
                    MediaDetector.updateTitle(tabId, title)
                }
            }
            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                if (icon != null) TabThumbs.saveFavicon(act, tabId, icon)
            }
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                act.showCustomView(view, callback, owner)
            }
            override fun onHideCustomView() {
                act.hideCustomView(notifyWebView = false)
            }
            override fun onPermissionRequest(request: PermissionRequest?) {
                val req = request ?: return
                val grant = req.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                if (grant.isNotEmpty()) req.grant(grant.toTypedArray()) else req.deny()
            }
        }
    }
}
