package com.shekh.bddm.browser

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.ShareActivity
import com.shekh.bddm.data.*
import com.shekh.bddm.service.DownloadService
import com.shekh.bddm.ui.BDDMTheme
import com.shekh.bddm.ui.TabularNumeralStyle
import com.shekh.bddm.ui.QrScannerDialog
import com.shekh.bddm.data.QrAction
import com.shekh.bddm.data.QrResultParser
import com.shekh.bddm.ui.ConfirmQueueSheet
import com.shekh.bddm.ui.MutedDark
import com.shekh.bddm.ui.SuccessDark
import com.shekh.bddm.ui.TextAccentDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.graphics.asImageBitmap

class BrowserActivity : ComponentActivity() {
    lateinit var store: BrowserStore
    var webView: WebView? = null
    /** Item 200: true while the browser is on screen, so a page cannot open print dialogs in the background. */
    var browserVisible: Boolean = false
    /** Item 126: the pull-to-refresh wrapper around the current WebView. */
    var refreshLayout: BrowserSwipeRefresh? = null
    @Volatile var addressEditing = false
    val tabViews = TabWebViews()
    val ui = BrowserUi()
    /** Item 169: file/photo picker for website uploads (all tabs share it). */
    val fileChooser = BrowserFileChooser()
    private val fileChooserLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result -> fileChooser.onResult(result.resultCode, result.data) }
    var customView: View? = null
    var customCallback: WebChromeClient.CustomViewCallback? = null
    /** Item 174: orientation to restore when leaving video fullscreen. */
    private var orientationBeforeFullscreen: Int? = null
    @Volatile var trustedLoad = false
    /** Item 149: bumped on every launcher tap so the screen can focus the address bar. */
    var newTabTick by mutableStateOf(0)
    /** Item 150: bumped when a link from another app opened a tab, so the screen switches to it. */
    var linkOpenedTick by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        browserVisible = true
        // Item 194: re-check for updates when the browser comes back (at most once every 6 hours).
        com.shekh.bddm.data.UpdateChecker.onAppVisible()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (isExternalManagerHandoff(intent)) setTheme(com.shekh.bddm.R.style.Theme_BDDM_Handoff)
        super.onCreate(savedInstanceState)
        fileChooser.launcher = fileChooserLauncher   // item 169
        if (redirectHandoffIfNeeded(intent, fromCreate = true)) return
        window.setFlags(
            android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        )
        store = BrowserStore(this, BDDMApp.instance.prefs)
        store.closeExpiredTabs().forEach { id -> TabThumbs.delete(this, id) }  // item 147
        store.clearExpiredHistory()                                            // item 148
        val startUrl = intent?.getStringExtra("query")
            ?: intent?.getStringExtra(android.app.SearchManager.QUERY)
            ?: intent?.dataString
        if (!startUrl.isNullOrBlank()) {
            val url = if (startUrl.startsWith("http")) startUrl else BDDMApp.instance.prefs.searchEngine + android.net.Uri.encode(startUrl)
            val cur = store.tabs.getOrNull(store.currentIndex())
            if (cur == null || cur.url.isNotBlank()) store.addTab(url = url) else { cur.url = url; store.saveTabs() }
        }
        if (savedInstanceState == null) consumeNewTabRequest()
        // Item 187: before this screen counts as "running", so the launcher can tell a cold start apart.
        consumeStartPageRequest()
        BDDMApp.instance.screensCreatedInProcess.incrementAndGet()
        setContent { BrowserRoot(this) }
    }

    /**
     * Item 187: the home-screen icon was tapped after BDDM was fully closed. Show a blank start
     * page (an open blank tab is reused, otherwise a new blank tab is added). Saved tabs are kept
     * and stay in the tab switcher. Runs even when Android hands back a savedInstanceState, because
     * a task kept in Recents after the process died is still a cold start from the icon.
     * A task reopened from Recents itself (launched-from-history) keeps its screen.
     */
    private fun consumeStartPageRequest() {
        val i = intent ?: return
        if (!i.getBooleanExtra(LaunchPolicy.EXTRA_START_PAGE, false)) return
        i.removeExtra(LaunchPolicy.EXTRA_START_PAGE)
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (!i.dataString.isNullOrBlank() || !i.getStringExtra("query").isNullOrBlank()) return
        val pick = LaunchPolicy.startPageTab(
            urls = store.tabs.map { it.url },
            incognito = store.tabs.map { it.incognito },
            current = store.currentIndex(),
        )
        if (pick < 0) store.addTab() else if (pick != store.currentIndex()) store.activate(pick)
    }

    /**
     * Item 149: an old home-screen shortcut opens a new tab (a blank one is reused) and asks the
     * screen to focus the address bar. Item 187: the icon itself no longer does this.
     */
    private fun consumeNewTabRequest() {
        if (intent?.getBooleanExtra(LaunchPolicy.EXTRA_NEW_TAB, false) != true) return
        intent.removeExtra(LaunchPolicy.EXTRA_NEW_TAB)
        val cur = store.tabs.getOrNull(store.currentIndex())
        when (LaunchPolicy.newTabFor(cur?.url, cur?.incognito == true)) {
            LaunchPolicy.NewTabAction.ReuseBlank -> cur?.let { store.touch(it) }
            LaunchPolicy.NewTabAction.Add -> store.addTab()
        }
        newTabTick++
    }

    override fun onPause() {
        browserVisible = false
        super.onPause()
    }

    override fun onStop() {
        if (::store.isInitialized) store.touchCurrent()   // item 147: leaving the browser counts as using the tab
        super.onStop()
    }

    override fun onDestroy() {
        fileChooser.cancelPending()   // item 169
        tabViews.clear()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (redirectHandoffIfNeeded(intent, fromCreate = false)) return
        consumeNewTabRequest()
        val url = intent.dataString ?: intent.getStringExtra("query")
        if (!url.isNullOrBlank()) {
            store.addTab(url = if (url.startsWith("http")) url else BDDMApp.instance.prefs.searchEngine + android.net.Uri.encode(url))
            linkOpenedTick++
        }
    }

    /**
     * Item 138: Vivaldi/Kiwi start this activity by setClassName (the component
     * saved when the user picked BDDM as the external download manager, which
     * used to be the only http VIEW handler). Forward to the popup and hide
     * this task. Never load the URL as a tab first — that is what showed the
     * in-app browser with the mp4 as a black page and the confirm sheet on top.
     */
    private fun redirectHandoffIfNeeded(intent: Intent?, fromCreate: Boolean): Boolean {
        if (intent == null || !isExternalManagerHandoff(intent)) return false
        val next = Intent(this, ShareActivity::class.java).apply {
            action = intent.action
            val d = intent.data
            val t = intent.type
            when {
                d != null && !t.isNullOrBlank() -> setDataAndType(d, t)
                d != null -> data = d
                !t.isNullOrBlank() -> type = t
            }
            intent.extras?.let { putExtras(it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        startActivity(next)
        overridePendingTransition(0, 0)
        moveTaskToBack(true)
        overridePendingTransition(0, 0)
        if (fromCreate) {
            finish()
            overridePendingTransition(0, 0)
        }
        return true
    }

    private fun isExternalManagerHandoff(intent: Intent?): Boolean {
        if (intent == null) return false
        val extras = stringExtras(intent)
        val url = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        val internal = intent.getBooleanExtra("com.shekh.bddm.INTERNAL", false)
        return HandoffPolicy.isExplicitComponentHandoff(
            action = intent.action,
            url = url,
            mime = intent.type,
            isInternalLaunch = internal,
            extras = extras,
            categories = intent.categories ?: emptySet(),
            scheme = intent.data?.scheme,
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        ) || HandoffPolicy.shouldConfirmFromBrowser(
            intent.action, url, intent.type, internal,
            extras = extras,
            categories = intent.categories ?: emptySet(),
            scheme = intent.data?.scheme,
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        )
    }

    private fun stringExtras(intent: Intent): Map<String, String> {
        val bundle = intent.extras ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (key in bundle.keySet()) {
            val v = bundle.get(key) ?: continue
            when (v) {
                is String -> if (v.isNotBlank()) out[key] = v
                is Number -> out[key] = v.toString()
                is Boolean -> out[key] = v.toString()
            }
        }
        return out
    }

    /** Item 203: the WebView whose page is fullscreen, the size wait, and a counter that drops stale callbacks. */
    private var fullscreenWebView: WebView? = null
    private var fullscreenSizeWait: Runnable? = null
    private var fullscreenSession = 0
    /** Report counter of [fullscreenWebView] when fullscreen started; a newer report belongs to this fullscreen. */
    private var fullscreenSeqAtStart = 0L
    /** True once this fullscreen session has applied a known video shape. */
    private var fullscreenShapeKnown = false

    // Item 174: WebChromeClient.onShowCustomView — landscape + immersive, no phone rotation needed.
    // Item 203: a vertical (9:16) video stays in portrait fullscreen instead.
    fun showCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?, source: WebView? = null) {
        val already = customView != null
        val wv = source ?: webView
        val seqNow = FullscreenVideoHooks.reportSeq(wv)
        // Reports from just before fullscreen starts (the fullscreen button touch, the page's
        // requestFullscreen call) are stored before onShowCustomView runs, so they are known here.
        val sinceStart = seqNow != fullscreenSeqAtStart
        if (!already) fullscreenSeqAtStart = seqNow
        val cached = FullscreenOrientation.shapeOf(FullscreenVideoHooks.cachedSize(wv))
        val trusted = FullscreenVideoHooks.cachedIsStrong(wv) && (!already || sinceStart)
        val initial = if (trusted) cached else FullscreenOrientation.Shape.UNKNOWN
        val decision = FullscreenOrientation.enter(requestedOrientation, orientationBeforeFullscreen, already, initial)
        orientationBeforeFullscreen = decision.savedOrientation
        customView = view
        customCallback = callback
        fullscreenWebView = wv
        fullscreenShapeKnown = initial != FullscreenOrientation.Shape.UNKNOWN
        requestedOrientation = decision.requestedOrientation
        applyImmersive(decision.immersive)
        ui.onFullscreen()
        val session = ++fullscreenSession
        cancelFullscreenSizeWait()
        if (!fullscreenShapeKnown && wv != null) {
            // Size not confirmed yet: ask the page now and wait briefly before falling back to landscape.
            val wait = Runnable {
                fullscreenSizeWait = null
                if (session != fullscreenSession || customView == null || fullscreenShapeKnown) return@Runnable
                val hint = FullscreenOrientation.shapeOf(FullscreenVideoHooks.cachedSize(wv))
                applyFullscreenShape(hint, timedOut = hint == FullscreenOrientation.Shape.UNKNOWN)
                fullscreenShapeKnown = true
            }
            fullscreenSizeWait = wait
            window.decorView.postDelayed(wait, FullscreenOrientation.SIZE_WAIT_MS)
        }
        queryFullscreenShape(wv, session, cached)
    }

    private fun queryFullscreenShape(wv: WebView?, session: Int, cached: FullscreenOrientation.Shape) {
        if (wv == null) return
        try {
            wv.evaluateJavascript(FullscreenVideoHooks.QUERY_JS) { raw ->
                if (session != fullscreenSession || customView == null) return@evaluateJavascript
                // A trusted fullscreen/touch report already applied for this fullscreen wins over the live query,
                // which cannot see into cross-origin player frames.
                if (fullscreenShapeKnown && FullscreenVideoHooks.cachedIsStrong(wv)) return@evaluateJavascript
                val live = FullscreenOrientation.shapeOf(raw)
                val shape = if (live != FullscreenOrientation.Shape.UNKNOWN) live
                    else if (cached != FullscreenOrientation.Shape.UNKNOWN) cached
                    else FullscreenOrientation.shapeOf(FullscreenVideoHooks.cachedSize(wv))
                if (shape != FullscreenOrientation.Shape.UNKNOWN) {
                    cancelFullscreenSizeWait()
                    applyFullscreenShape(shape, timedOut = false)
                    fullscreenShapeKnown = true
                }
            }
        } catch (_: Throwable) { }
    }

    /** Item 203: the page reported the fullscreen video size (maybe after fullscreen started). */
    fun onFullscreenVideoSize(wv: WebView, size: String) {
        if (customView == null || wv !== fullscreenWebView) return
        val shape = FullscreenOrientation.shapeOf(size)
        if (shape == FullscreenOrientation.Shape.UNKNOWN) return
        cancelFullscreenSizeWait()
        applyFullscreenShape(shape, timedOut = false)
        fullscreenShapeKnown = true
    }

    private fun applyFullscreenShape(shape: FullscreenOrientation.Shape, timedOut: Boolean) {
        val target = FullscreenOrientation.onSizeKnown(shape, orientationBeforeFullscreen, requestedOrientation, timedOut)
        if (target != null) requestedOrientation = target
    }

    private fun cancelFullscreenSizeWait() {
        fullscreenSizeWait?.let { window.decorView.removeCallbacks(it) }
        fullscreenSizeWait = null
    }

    /**
     * Leave video fullscreen and restore the previous orientation.
     * [notifyWebView] is true when the user pressed Back (so the page is told
     * to exit), and false when the page itself called onHideCustomView.
     */
    fun hideCustomView(notifyWebView: Boolean = false) {
        if (customView == null && customCallback == null && orientationBeforeFullscreen == null) return
        val cb = customCallback
        val decision = FullscreenOrientation.exit(orientationBeforeFullscreen)
        customView = null
        customCallback = null
        orientationBeforeFullscreen = null
        fullscreenSession++
        cancelFullscreenSizeWait()
        fullscreenWebView = null
        fullscreenShapeKnown = false
        requestedOrientation = decision.requestedOrientation
        applyImmersive(decision.immersive)
        ui.onFullscreen()
        if (notifyWebView) cb?.onCustomViewHidden()
    }

    private fun applyImmersive(on: Boolean) {
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        val controller = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            controller.hide(bars)
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            controller.show(bars)
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && customView != null) applyImmersive(true)
    }

}


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserRoot(act: BrowserActivity) {
    val prefs = BDDMApp.instance.prefs
    val store = act.store
    var tabTick by remember { mutableStateOf(0) }
    val tabs = store.tabs
    var idx by remember { mutableStateOf(store.currentIndex()) }
    val tab = tabs.getOrNull(idx) ?: tabs.first()
    var address by remember { mutableStateOf(tab.url) }
    var pageProgress by remember { mutableStateOf("" to 100) }
    var field by remember { mutableStateOf(TextFieldValue(tab.url)) }
    var addrFocused by remember { mutableStateOf(false) }
    var userTyped by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf(listOf<Suggestion>()) }
    var histSnap by remember { mutableStateOf(listOf<HistoryEntry>()) }
    var markSnap by remember { mutableStateOf(listOf<Bookmark>()) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val detectedAll by MediaDetector.all.collectAsState()
    val detected = detectedAll[tab.id].orEmpty()
    var probing by remember { mutableStateOf(false) }
    // Items 171 / 172: long-press menu for images and links.
    var longPress by remember { mutableStateOf<LongPressTarget?>(null) }
    var showDetected by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var incognitoSpace by remember { mutableStateOf(false) }
    var showShieldMenu by remember { mutableStateOf(false) }
    var snack by remember { mutableStateOf<String?>(null) }
    var fullscreenTick by remember { mutableStateOf(0) }
    var showMenu by remember { mutableStateOf(false) }
    // Items 206 / 207: Desktop site and Translate page.
    var desktopTick by remember { mutableStateOf(0) }
    var translateTick by remember { mutableStateOf(0) }
    var translateBarHidden by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val l: (String) -> Unit = { translateTick++ }
        PageTranslator.addListener(l)
        onDispose { PageTranslator.removeListener(l) }
    }
    // Item 196: QR code scanner (address bar and menu) and its result dialog for non-links.
    var showQr by remember { mutableStateOf(false) }
    var qrResult by remember { mutableStateOf<QrAction?>(null) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    SideEffect { act.addressEditing = editing }
    var bookmarkTick by remember { mutableStateOf(0) }
    val addressFocus = remember { FocusRequester() }
    var blocked by remember { mutableStateOf(0) }
    var adOn by remember { mutableStateOf(prefs.adblockOnFor(AdBlocker.hostOf(tab.url) ?: "")) }
    val pending by PendingQueue.items.collectAsState()
    val sheetOpen by PendingQueue.open.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val ad = BDDMApp.instance.adBlocker
    val snackHost = remember { SnackbarHostState() }
    LaunchedEffect(snack) {
        val msg = snack ?: return@LaunchedEffect
        snackHost.showSnackbar(msg)
        snack = null
    }
    // The field follows the page address unless the user is editing it.
    LaunchedEffect(address, addrFocused) {
        if (!addrFocused && field.text != address) field = TextFieldValue(address)
    }
    // Item 106: suggestions while typing (local at once, Google after a short pause).
    LaunchedEffect(field.text, addrFocused, userTyped) {
        val q = field.text.trim()
        if (!addrFocused || !userTyped || q.isEmpty()) { suggestions = emptyList(); return@LaunchedEffect }
        val loc = Suggestions.local(q, histSnap, markSnap)
        suggestions = Suggestions.merge(q, loc, emptyList())
        if (prefs.searchSuggestions) {
            delay(150)
            val remote = withContext(Dispatchers.IO) { Suggestions.fetchGoogle(q) }
            suggestions = Suggestions.merge(q, loc, remote)
        }
    }

    fun load(raw: String) {
        val text = raw.trim()
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.contains(".") && !text.contains(' ') -> "https://$text"
            text.isBlank() -> return
            else -> prefs.searchEngine + android.net.Uri.encode(text)
        }
        address = url
        field = TextFieldValue(url)
        userTyped = false
        editing = false
        suggestions = emptyList()
        focusManager.clearFocus()
        keyboard?.hide()
        tab.url = url
        tab.userNavigated = true
        store.touch(tab)
        BrowserNetworkFallback.clearAttempted(tab.id)
        BrowserNetworkFallback.prepareForNavigation(tab.id, url) {
            act.trustedLoad = true
            BrowserNetworkFallback.onAppLoad(tab.id, url)
            act.webView?.loadUrl(url)
        }
    }

    fun showTab(id: String) {
        val i = store.tabs.indexOfFirst { it.id == id }
        if (i < 0) return
        idx = i
        store.activate(i)
        address = store.tabs[i].url
    }

    fun destroyTabView(id: String) {
        act.tabViews.remove(id)
        TabThumbs.delete(ctx, id)
        MediaDetector.release(id)
    }

    /** Item 128: close this tab and show the page that opened it, without reloading that page. */
    fun closeTabAndReturnToOpener(id: String) {
        val t = store.tabs.find { it.id == id } ?: return
        val opener = t.openerId?.takeIf { oid -> store.tabs.any { it.id == oid && it.id != id } } ?: return
        destroyTabView(id)
        store.closeTab(id, selectId = opener)
        val i = store.currentIndex()
        idx = i
        address = store.tabs.getOrNull(i)?.url ?: ""
    }

    /** Close a download-only popup and return to its opener without reloading that page. */
    fun closeDownloadPopup(id: String) {
        val t = store.tabs.find { it.id == id } ?: return
        if (!DownloadTabPolicy.shouldCloseAfterDownload(
                t.openerId, t.openedAsPopup, t.hasRealContent, t.userNavigated, t.url, t.mainFrameBecameDownload,
            )) return
        closeTabAndReturnToOpener(id)
    }

    /** Item 147 / 148: close tabs unused for the chosen time (never the active one) and drop old history. */
    fun cleanUpOld() {
        val gone = store.closeExpiredTabs()
        if (gone.isNotEmpty()) {
            gone.forEach { destroyTabView(it) }
            idx = store.currentIndex()
            tabTick++
        }
        store.clearExpiredHistory()
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            withContext(Dispatchers.Main) { cleanUpOld() }
        }
    }

    /** Item 146: the download-catcher icon in the address bar. */
    fun onCatcherTap() {
        if (probing) return
        MediaHooks.rescan(act.webView)
        if (detected.isNotEmpty()) {
            showDetected = true
        } else {
            probing = true
            scope.launch {
                val found = findVideosOnPage(tab.url, tab.title)
                probing = false
                if (!found) snack = if (!tab.url.startsWith("http")) "Open a page with a video first."
                    else "No video found yet. Press play on the video, then tap again."
            }
        }
    }

    /** Item 145: Search button focuses the address bar for typing. */
    fun focusAddress() { editing = true }
    // Item 149: a launcher tap shows the new tab and opens the address bar with the keyboard.
    LaunchedEffect(act.newTabTick) {
        if (act.newTabTick > 0) {
            showTabs = false; showMenu = false; showDetected = false
            showBookmarks = false; showHistory = false; showShieldMenu = false
            idx = store.currentIndex()
            address = store.tabs.getOrNull(idx)?.url ?: ""
            field = TextFieldValue(address)
            tabTick++
            editing = true
        }
    }
    // Item 150: a link opened from another app became a new tab: show it.
    LaunchedEffect(act.linkOpenedTick) {
        if (act.linkOpenedTick > 0) {
            showTabs = false; showMenu = false; showDetected = false
            showBookmarks = false; showHistory = false; showShieldMenu = false
            editing = false
            idx = store.currentIndex()
            address = store.tabs.getOrNull(idx)?.url ?: ""
            field = TextFieldValue(address)
            tabTick++
        }
    }
    LaunchedEffect(editing, act.newTabTick) {
        if (editing) {
            androidx.compose.runtime.withFrameNanos { }
            try { addressFocus.requestFocus() } catch (_: Exception) { }
            keyboard?.show()
            delay(250)
            if (editing) keyboard?.show()
        }
    }

    fun openInNewTab(url: String, asPopup: Boolean = false, fromTabId: String = tab.id) {
        act.trustedLoad = true
        val from = store.tabs.find { it.id == fromTabId }
        store.addTab(
            incognito = from?.incognito == true,
            url = url,
            openerId = if (asPopup) fromTabId else null,
            openedAsPopup = asPopup,
        )
        idx = store.currentIndex()
        address = url
    }

    fun considerOpen(url: String, fromTabId: String = tab.id) {
        val from = store.tabs.find { it.id == fromTabId } ?: tab
        val toHost = OpenPolicy.normalize(AdBlocker.hostOf(url)) ?: return
        val fromHost = OpenPolicy.normalize(AdBlocker.hostOf(from.url)) ?: ""
        // Item 176: never show the "Open this site?" prompt. Open in a new tab
        // unless this source host has a saved BLOCK policy.
        if (OpenPolicy.shouldOpenInNewTab(from.url, fromHost, toHost, prefs.openPolicy(fromHost))) {
            openInNewTab(url, asPopup = true, fromTabId = fromTabId)
        }
    }

    act.ui.setAddress = { address = it }
    act.ui.setProgress = { id, p -> pageProgress = id to p }
    act.ui.setBlocked = { blocked = it }
    act.ui.snack = { snack = it }
    act.ui.considerOpen = { fromId, u -> considerOpen(u, fromId) }
    act.ui.onDownload = { id -> closeDownloadPopup(id) }
    act.ui.onPopupCreated = { id -> showTab(id) }
    act.ui.onCloseWindow = { id -> closeTabAndReturnToOpener(id) }
    act.ui.onLongPress = { t -> longPress = t }
    act.ui.onFullscreen = { fullscreenTick++ }
    var canGoBack by remember { mutableStateOf(false) }
    fun refreshCanGoBack() { canGoBack = act.webView?.canGoBack() == true }
    act.ui.onHistoryChanged = { refreshCanGoBack() }
    LaunchedEffect(tab.id, address, idx, fullscreenTick) { refreshCanGoBack() }
    val fallbackMap by BrowserNetworkFallback.tabTransports.collectAsState()
    val fallbackTransport = fallbackMap[tab.id]
    LaunchedEffect(tab.id) { BrowserNetworkFallback.syncProxyForActiveTab(tab.id) }

    fun exitFullscreen() {
        act.hideCustomView(notifyWebView = true)
    }

    fun dismissOverlays(): Boolean {
        when {
            showMenu -> { showMenu = false; return true }
            showShieldMenu -> { showShieldMenu = false; return true }
            showTabs -> { showTabs = false; return true }
            showDetected -> { showDetected = false; return true }
            showBookmarks -> { showBookmarks = false; return true }
            showHistory -> { showHistory = false; return true }
            sheetOpen -> {
                val ids = pending.map { it.sourceTabId }.filter { it.isNotBlank() }.distinct()
                PendingQueue.close()
                ids.forEach { closeDownloadPopup(it) }
                return true
            }
            suggestions.isNotEmpty() -> {
                suggestions = emptyList()
                focusManager.clearFocus()
                keyboard?.hide()
                return true
            }
            addrFocused -> {
                userTyped = false
                address = tab.url
                field = TextFieldValue(tab.url)
                focusManager.clearFocus()
                keyboard?.hide()
                return true
            }
            else -> return false
        }
    }

    val openerOpen = tab.openerId?.let { oid -> store.tabs.any { it.id == oid } } == true
    val hasOverlay = showTabs || showMenu || showShieldMenu || showDetected || showBookmarks ||
        showHistory || sheetOpen || (suggestions.isNotEmpty() && addrFocused) || addrFocused
    val interceptBack = BrowserBackPolicy.shouldIntercept(
        isFullscreen = act.customView != null,
        hasOverlay = hasOverlay,
        canGoBack = canGoBack,
        openerId = tab.openerId,
        openerOpen = openerOpen,
    )
    // Disabled when leaving the browser so Android 13+ can play the predictive back gesture.
    BackHandler(enabled = interceptBack) {
        when (BrowserBackPolicy.decide(
            isFullscreen = act.customView != null,
            hasOverlay = hasOverlay,
            canGoBack = act.webView?.canGoBack() == true,
            openerId = tab.openerId,
            openerOpen = openerOpen,
        )) {
            BrowserBackAction.EXIT_FULLSCREEN -> exitFullscreen()
            BrowserBackAction.DISMISS_UI -> dismissOverlays()
            BrowserBackAction.GO_BACK_IN_TAB -> {
                act.webView?.goBack()
                refreshCanGoBack()
            }
            BrowserBackAction.CLOSE_TO_OPENER -> closeTabAndReturnToOpener(tab.id)
            BrowserBackAction.LEAVE_BROWSER -> act.finish()
        }
    }

    val bookmarked = remember(tab.url, bookmarkTick) { store.isBookmarked(tab.url) }
    val tabCount = tabTick.let { store.tabs.size }

    val currentTheme by prefs.themeFlow.collectAsState()
    BDDMTheme(currentTheme) {
        val c = BDDMTheme.colors
        Box(Modifier.fillMaxSize()) {
        Scaffold(snackbarHost = { SnackbarHost(snackHost) }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).background(MaterialTheme.colorScheme.background)) {
                // Items 144 / 146: only a rounded address bar on top. The domain shows until the user taps to edit.
                val showFull = editing || addrFocused
                val domain = AddressDisplay.domain(address)
                val badge = remember(detected) { CatcherBadge.count(detected) }
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = c.surface,
                    border = androidx.compose.foundation.BorderStroke(
                        width = if (addrFocused) 1.5.dp else 1.dp,
                        color = if (addrFocused) c.accent else c.border,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp).height(48.dp),
                ) {
                    Row(Modifier.fillMaxSize().padding(start = 15.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val isHttps = !showFull && AddressDisplay.isSecure(address)
                        Icon(
                            if (isHttps) Icons.Default.Lock else Icons.Default.Search,
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = if (isHttps) c.success else c.textSecondary,
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                            if (showFull) {
                                BasicTextField(
                                    value = field,
                                    onValueChange = {
                                        if (it.text != field.text) userTyped = true
                                        field = it
                                        address = it.text
                                    },
                                    modifier = Modifier.fillMaxWidth().focusRequester(addressFocus).onFocusChanged { st ->
                                        val was = addrFocused
                                        addrFocused = st.isFocused
                                        if (!st.isFocused && was) {
                                            // Left the bar without pressing Go: show the real address again.
                                            editing = false
                                            userTyped = false
                                            address = tab.url
                                            field = TextFieldValue(tab.url)
                                        }
                                        if (st.isFocused && !was) {
                                            userTyped = false
                                            // Item 105: tapping the bar selects the whole URL (Chrome-style).
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    histSnap = store.history()
                                                    markSnap = store.bookmarks()
                                                }
                                            }
                                            scope.launch {
                                                for (d in longArrayOf(30, 120, 300)) {
                                                    delay(d)
                                                    if (addrFocused && !userTyped) field = field.copy(selection = TextRange(0, field.text.length))
                                                }
                                            }
                                        }
                                    },
                                    singleLine = true,
                                    textStyle = LocalTextStyle.current.copy(fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(onGo = { load(field.text) }),
                                    decorationBox = { inner ->
                                        if (field.text.isEmpty()) Text("Search or type address", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        inner()
                                    },
                                )
                            } else {
                                Text(
                                    domain.ifBlank { "Search or type address" },
                                    fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (domain.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.fillMaxSize().clickable { editing = true }.wrapContentHeight(Alignment.CenterVertically),
                                )
                            }
                        }
                        // Item 196: QR scanner button, only while editing the address or on a new tab / home page.
                        val onStartPage = !tab.url.startsWith("http") || tab.url == AddressDisplay.homeUrl(prefs.searchEngine)
                        if (showFull || onStartPage) {
                            Box(
                                Modifier.size(38.dp).clip(CircleShape).clickable {
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    showQr = true
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.QrCodeScanner, "Scan QR code", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        // Item 218: persistent small indicator while this tab is served over the fallback network.
                        if (!showFull && fallbackTransport != null) {
                            Box(
                                Modifier
                                    .padding(end = 4.dp)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(c.accentContainer)
                                    .border(1.dp, c.accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                    .clickable { snack = fallbackTransport.detailNotice() }
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (fallbackTransport == FallbackTransport.CELLULAR) Icons.Default.SignalCellularAlt else Icons.Default.Wifi,
                                    contentDescription = fallbackTransport.indicatorLabel(),
                                    modifier = Modifier.size(14.dp),
                                    tint = c.accent,
                                )
                            }
                        }
                        // Item 146: BDDM's own download catcher, with the number of items found on this page.
                        // Item 213: the outer box is NOT clipped, so the count badge in its top-end corner
                        // is drawn in full. The circle clip/background lives only on the inner 34dp button.
                        Box(
                            Modifier.size(40.dp).clickable { onCatcherTap() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(34.dp).clip(CircleShape)
                                    .background(if (badge > 0) c.accentContainer else Color.Transparent),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (probing) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                                } else {
                                    Icon(
                                        Icons.Default.Download,
                                        "Find downloads on this page",
                                        modifier = Modifier.size(20.dp),
                                        tint = if (badge > 0) c.accent else c.textSecondary,
                                    )
                                }
                            }
                            if (badge > 0 && !probing) {
                                Box(
                                    Modifier.align(Alignment.TopEnd)
                                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                        .clip(CircleShape).background(c.accent)
                                        .padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        CatcherBadge.text(badge),
                                        style = TabularNumeralStyle,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = c.onAccent,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    // Item 126: SwipeRefreshLayout needs one fixed child, so tabs swap inside a frame.
                    AndroidView(factory = { c ->
                        BrowserSwipeRefresh(c, act).apply {
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            addView(FrameLayout(c).apply { id = R_ID_WEB_FRAME }, ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                            act.refreshLayout = this
                        }
                    }, modifier = Modifier.fillMaxSize(), update = { swipe ->
                        val container = swipe.findViewById<FrameLayout>(R_ID_WEB_FRAME)
                        act.refreshLayout = swipe
                        val wv = act.tabViews.obtain(act, container.context, tab.id, loadUrl = true, url = tab.url)
                        if (wv.parent !== container) {
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            container.removeAllViews()
                            container.addView(wv, FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            ))
                        }
                        act.webView = wv
                    })
                    // Item 124: Chrome-style thin load bar right under the address bar.
                    val (progTab, prog) = pageProgress
                    if (progTab == tab.id && PullRefreshPolicy.progressVisible(prog)) {
                        LinearProgressIndicator(
                            progress = { prog.coerceIn(5, 100) / 100f },
                            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().height(2.5.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.Transparent,
                        )
                    }
                    // Item 207: translate bar.
                    run {
                        val tLang = translateTick.let { PageTranslator.activeLang(tab.id) }
                        if (tLang != null && !translateBarHidden && act.customView == null) {
                            Box(Modifier.align(Alignment.TopCenter)) {
                                TranslateBar(
                                    lang = tLang,
                                    failed = false,
                                    onPick = { code ->
                                        act.getSharedPreferences("bddm_browser", android.content.Context.MODE_PRIVATE)
                                            .edit().putString("translateLang", code).apply()
                                        PageTranslator.start(tab.id, act.tabViews.get(tab.id), code)
                                    },
                                    onShowOriginal = { PageTranslator.stop(tab.id, act.tabViews.get(tab.id)) },
                                    onClose = { translateBarHidden = true },
                                )
                            }
                        }
                    }
                    if (suggestions.isNotEmpty() && addrFocused) {
                        SuggestionList(
                            suggestions,
                            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 8.dp),
                            onPick = { s -> load(s.url ?: s.text) },
                        )
                    }
                }
                // Item 145: bottom bar - Home, Bookmarks, Search, Tabs, Menu. Item 211 adds Downloads beside Home.
                Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
                    Surface(color = c.surface, tonalElevation = 0.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                        BarButton(Modifier.weight(1f), onClick = { load(AddressDisplay.homeUrl(prefs.searchEngine)) }) {
                            Icon(Icons.Default.Home, "Home")
                        }
                        // Item 211: Downloads right beside Home opens the full download manager, the same screen the menu's Downloads item used to open.
                        BarButton(Modifier.weight(1f), onClick = { openDownloads(act) }) {
                            Icon(Icons.Outlined.Download, "Downloads")
                        }
                        // Tap: bookmark list. Long-press: add or remove this page.
                        BarButton(Modifier.weight(1f), onClick = { showBookmarks = true }, onLongClick = {
                            if (!tab.url.startsWith("http")) { snack = "Open a page first." }
                            else {
                                val on = store.toggleBookmark(tab.title, tab.url)
                                bookmarkTick++
                                snack = if (on) "Bookmark added." else "Bookmark removed."
                            }
                        }) {
                            Icon(if (bookmarked) Icons.Default.Star else Icons.Default.StarBorder, "Bookmarks",
                                tint = if (bookmarked) c.accent else c.text)
                        }
                        BarButton(Modifier.weight(1f), onClick = { focusAddress() }) { Icon(Icons.Default.Search, "Search") }
                        BarButton(Modifier.weight(1f), onClick = {
                            captureCurrent(act, tab.id)
                            incognitoSpace = tab.incognito
                            showTabs = true
                        }) {
                            Box(
                                Modifier.size(24.dp).clip(RoundedCornerShape(7.dp))
                                    .border(1.6.dp, c.text, RoundedCornerShape(7.dp)),
                                contentAlignment = Alignment.Center,
                            ) { Text("$tabCount", style = TabularNumeralStyle, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = c.text) }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            IconButton(onClick = { showMenu = true }) { Icon(Icons.Default.MoreVert, "Menu") }
                            DropdownMenu(showMenu, { showMenu = false }) {
                                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                                    IconButton(onClick = { showMenu = false; act.webView?.goBack() }) { Icon(Icons.Default.ArrowBack, "Back") }
                                    IconButton(onClick = { showMenu = false; act.webView?.goForward() }) { Icon(Icons.Default.ArrowForward, "Forward") }
                                    IconButton(onClick = { showMenu = false; act.webView?.reload() }) { Icon(Icons.Default.Refresh, "Reload") }
                                }
                                HorizontalDivider()
                                // Item 211: the Downloads menu entry moved to the bottom-bar Downloads icon beside Home.
                                DropdownMenuItem(
                                    text = { Text("Scan QR code") },
                                    leadingIcon = { Icon(Icons.Default.QrCodeScanner, null) },
                                    onClick = { showMenu = false; showQr = true },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("New tab") }, onClick = {
                                    showMenu = false; store.addTab(); idx = store.currentIndex(); address = ""; tabTick++
                                })
                                DropdownMenuItem(text = { Text("New incognito tab") }, onClick = {
                                    showMenu = false; store.addTab(incognito = true); idx = store.currentIndex(); address = ""; tabTick++
                                })
                                DropdownMenuItem(text = { Text("Bookmarks") }, onClick = { showMenu = false; showBookmarks = true })
                                DropdownMenuItem(text = { Text("History") }, onClick = { showMenu = false; showHistory = true })
                                DropdownMenuItem(
                                    text = { Text(if (bookmarked) "Remove bookmark" else "Bookmark this page") },
                                    onClick = {
                                        showMenu = false
                                        if (!tab.url.startsWith("http")) { snack = "Open a page first." }
                                        else {
                                            val on = store.toggleBookmark(tab.title, tab.url)
                                            bookmarkTick++
                                            snack = if (on) "Bookmark added." else "Bookmark removed."
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (blocked > 0) "Ad blocker ($blocked blocked)" else "Ad blocker") },
                                    leadingIcon = { Icon(Icons.Default.VerifiedUser, null, tint = if (adOn) c.success else c.muted) },
                                    onClick = { showMenu = false; showShieldMenu = true },
                                )
                                // Item 207: translate this page (English by default, or the last language chosen).
                                DropdownMenuItem(
                                    text = { Text(if (translateTick.let { PageTranslator.activeLang(tab.id) } != null) "Translate page (on)" else "Translate page") },
                                    leadingIcon = { Icon(Icons.Default.Translate, null) },
                                    trailingIcon = {
                                        if (translateTick.let { PageTranslator.activeLang(tab.id) } != null) Icon(Icons.Default.Check, "Translating")
                                    },
                                    onClick = {
                                        showMenu = false
                                        if (!tab.url.startsWith("http")) { snack = "Open a page first."; return@DropdownMenuItem }
                                        translateBarHidden = false
                                        val lang = act.getSharedPreferences("bddm_browser", android.content.Context.MODE_PRIVATE)
                                            .getString("translateLang", "en") ?: "en"
                                        PageTranslator.start(tab.id, act.tabViews.get(tab.id), lang)
                                    },
                                )
                                // Item 206: per-tab Desktop site.
                                run {
                                    val desktopOn = desktopTick.let { tab.desktopMode }
                                    DropdownMenuItem(
                                        text = { Text("Desktop site") },
                                        leadingIcon = { Icon(Icons.Default.DesktopWindows, null) },
                                        trailingIcon = {
                                            Checkbox(checked = desktopOn, onCheckedChange = null)
                                        },
                                        onClick = {
                                            showMenu = false
                                            val on = !tab.desktopMode
                                            tab.desktopMode = on
                                            store.saveTabs()
                                            desktopTick++
                                            DesktopMode.apply(act.tabViews.get(tab.id), on)
                                        },
                                    )
                                }
                                DropdownMenuItem(text = { Text("Download all videos on this page") }, onClick = {
                                    showMenu = false
                                    if (!tab.url.startsWith("http")) { snack = "Open a page first."; return@DropdownMenuItem }
                                    snack = "Looking for videos on this page…"
                                    scope.launch {
                                        val n = findAllOnPage(tab.url, tab.title)
                                        snack = if (n > 0) "Found $n video(s)." else "No video list found on this page."
                                    }
                                })
                                DropdownMenuItem(text = { Text("Save as PDF") }, onClick = {
                                    showMenu = false
                                    saveAsPdf(act, tab.title.ifBlank { "page" })
                                })
                                DropdownMenuItem(text = { Text("Share") }, onClick = {
                                    showMenu = false
                                    val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, tab.url) }
                                    ctx.startActivity(Intent.createChooser(send, "Share"))
                                })
                            }
                        }
                    }
                    }
                }
            }
        }
        if (showQr) {
            QrScannerDialog(
                onText = { raw ->
                    showQr = false
                    when (val a = QrResultParser.parse(raw)) {
                        is QrAction.Open -> load(a.url)
                        QrAction.Empty -> snack = "This QR code is empty."
                        else -> qrResult = a
                    }
                },
                onClose = { showQr = false },
                hint = "Point the camera at a QR code. Links open in this tab.",
                reason = "BDDM uses the camera only to read QR codes.",
                allowPickImage = true,
            )
        }
        qrResult?.let { r ->
            QrResultDialog(
                result = r,
                onDismiss = { qrResult = null },
                onCopy = { value ->
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("QR code", value))
                    qrResult = null
                    snack = "Copied."
                },
                onSearch = { q -> qrResult = null; load(prefs.searchEngine + android.net.Uri.encode(q)) },
                onOpen = { u -> qrResult = null; load(u) },
            )
        }
        if (showDetected) {
            LaunchedEffect(detected) { MediaEnricher.enrichAll(scope, tab.id, detected) }
            DetectedMediaSheet(
                items = detected,
                pageThumb = MediaDetector.pageThumb(tab.id),
                pageTitle = tab.title,
                onDismiss = { showDetected = false },
                onDownload = { picks, later ->
                    showDetected = false
                    picks.forEach { Downloads.startPending(ctx, it.toPending(tab.title), later) }
                    snack = when {
                        picks.isEmpty() -> null
                        later -> "Saved ${picks.size} for later."
                        else -> "Started ${picks.size} download${if (picks.size == 1) "" else "s"}."
                    }
                },
                onPreview = { pick -> preview(act, pick) { snack = it } },
                onCopy = { u ->
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("link", u))
                    snack = "Link copied."
                },
                onRemove = { urls -> MediaDetector.remove(tab.id, urls) },
                onOpenDownloads = { showDetected = false; openDownloads(act) },
            )
        }
        if (sheetOpen && pending.isNotEmpty()) {
            ConfirmQueueSheet(
                items = pending,
                onChange = { PendingQueue.update(it) },
                onDismiss = {
                    val ids = pending.map { it.sourceTabId }.filter { it.isNotBlank() }.distinct()
                    PendingQueue.close()
                    ids.forEach { closeDownloadPopup(it) }
                },
                onConfirm = { later ->
                    val selected = pending.filter { it.selected }
                    val ids = pending.map { it.sourceTabId }.filter { it.isNotBlank() }.distinct()
                    PendingQueue.close()
                    selected.forEach { item ->
                        Downloads.startPending(ctx, item, later)
                    }
                    ids.forEach { closeDownloadPopup(it) }
                },
            )
        }
        val lp = longPress
        if (lp != null) {
            fun copyText(u: String) {
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("link", u))
                snack = "Link copied."
            }
            fun openTab(u: String) {
                if (LongPressMenu.isBlob(u)) {
                    snack = "This link can't be opened in a new tab."
                    return
                }
                openInNewTab(u, fromTabId = lp.tabId)
            }
            LongPressSheet(
                target = lp,
                onDownloadImage = { u -> longPress = null; LongPressSupport.download(act, lp.tabId, u, image = true) },
                onOpenImage = { u -> longPress = null; openTab(u) },
                onCopyImage = { u -> longPress = null; copyText(u) },
                onOpenLink = { u -> longPress = null; openTab(u) },
                onCopyLink = { u -> longPress = null; copyText(u) },
                onDownloadLink = { u -> longPress = null; LongPressSupport.download(act, lp.tabId, u, image = false) },
                onDismiss = { longPress = null },
            )
        }
        if (showTabs) {
            val thumbs = tabs.associate { it.id to TabThumbs.loadThumb(ctx, it.id) }
            val favs = tabs.associate { it.id to TabThumbs.loadFavicon(ctx, it.id) }
            TabSwitcher(
                tabs = tabs.toList(),
                currentId = tab.id,
                incognitoSpace = incognitoSpace,
                thumbs = thumbs,
                favicons = favs,
                onSelect = { tSel ->
                    val i = tabs.indexOfFirst { it.id == tSel.id }
                    if (i >= 0) {
                        idx = i; store.activate(i); address = tSel.url; tabTick++
                    }
                    showTabs = false
                },
                onClose = { tSel ->
                    destroyTabView(tSel.id)
                    store.closeTab(tSel.id)
                    idx = store.currentIndex()
                    address = store.tabs.getOrNull(idx)?.url ?: ""
                    tabTick++
                },
                onNewTab = { incog ->
                    store.addTab(incognito = incog)
                    idx = store.currentIndex()
                    address = ""
                    tabTick++
                    showTabs = false
                },
                onCloseAll = {
                    val gone = store.tabs.filter { it.incognito == incognitoSpace }
                    gone.forEach { destroyTabView(it.id) }
                    store.closeAll(incognitoOnly = incognitoSpace)
                    idx = store.currentIndex()
                    address = store.tabs.getOrNull(idx)?.url ?: ""
                    tabTick++
                    showTabs = false
                },
                onCloseOthers = {
                    store.tabs.filter { it.id != tab.id }.forEach { destroyTabView(it.id) }
                    store.closeOthers(tab.id)
                    idx = store.currentIndex()
                    tabTick++
                },
                onDismiss = { showTabs = false },
                onToggleIncognitoSpace = { incognitoSpace = !incognitoSpace },
                onMessage = { snack = it },
            )
        }
        if (showShieldMenu) {
            val host = AdBlocker.hostOf(tab.url)
            AlertDialog(
                onDismissRequest = { showShieldMenu = false },
                title = { Text("Ad blocker") },
                text = {
                    Column {
                        Text(if (blocked > 0) "$blocked blocked on this page" else "No requests blocked", fontWeight = FontWeight.Medium)
                        if (host != null) {
                            Text(host, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Block ads on this site", modifier = Modifier.weight(1f), fontSize = 14.sp)
                                Switch(checked = adOn, onCheckedChange = {
                                    adOn = it
                                    prefs.setAdblockFor(host, it)
                                    act.webView?.reload()
                                })
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showShieldMenu = false }) { Text("Close") } },
            )
        }
        if (showBookmarks) {
            val marks = remember(bookmarkTick) { store.bookmarks() }
            AlertDialog(
                onDismissRequest = { showBookmarks = false },
                title = { Text("Bookmarks") },
                text = {
                    if (marks.isEmpty()) Text("No bookmarks yet.")
                    else LazyColumn {
                        items(marks.size) { i ->
                            val b = marks[i]
                            ListItem(
                                headlineContent = { Text(b.title, maxLines = 1) },
                                supportingContent = { Text(b.url, maxLines = 1, fontSize = 12.sp) },
                                modifier = Modifier.clickable { load(b.url); showBookmarks = false },
                                trailingContent = {
                                    IconButton(onClick = { store.removeBookmark(b.id); bookmarkTick++ }) {
                                        Icon(Icons.Default.Delete, null)
                                    }
                                },
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showBookmarks = false }) { Text("Close") } },
                dismissButton = {
                    if (tab.url.startsWith("http")) {
                        TextButton(onClick = {
                            val on = store.toggleBookmark(tab.title, tab.url)
                            bookmarkTick++
                            snack = if (on) "Bookmark added." else "Bookmark removed."
                        }) { Text(if (bookmarked) "Remove this page" else "Add this page") }
                    }
                },
            )
        }
        if (showHistory) {
            val hist = store.history()
            AlertDialog(
                onDismissRequest = { showHistory = false },
                title = { Text("History") },
                text = {
                    if (hist.isEmpty()) Text("No history yet.")
                    else LazyColumn {
                        items(hist.size) { i ->
                            val h = hist[i]
                            ListItem(
                                headlineContent = { Text(h.title, maxLines = 1) },
                                supportingContent = { Text(h.url, maxLines = 1, fontSize = 12.sp) },
                                modifier = Modifier.clickable { load(h.url); showHistory = false },
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Close") } },
                dismissButton = { TextButton(onClick = { store.clearHistory(); showHistory = false }) { Text("Clear") } },
            )
        }
        val fs = act.customView
        if (fs != null && fullscreenTick >= 0) {
            AndroidView(factory = {
                (fs.parent as? ViewGroup)?.removeView(fs)
                fs
            }, modifier = Modifier.fillMaxSize(), update = {})
        }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BarButton(modifier: Modifier, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxHeight().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun SuggestionList(items: List<Suggestion>, modifier: Modifier, onPick: (Suggestion) -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(items.size) { i ->
                val s = items[i]
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(s) }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        when (s.kind) {
                            Suggestion.Kind.BOOKMARK -> Icons.Default.Star
                            Suggestion.Kind.HISTORY -> Icons.Default.History
                            Suggestion.Kind.SEARCH -> Icons.Default.Search
                        },
                        null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        if (s.subtitle.isNotBlank()) {
                            Text(s.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** Turns a pick from the sheet into a download: files go to the multi-part engine, streams to yt-dlp. */
private fun MediaPick.toPending(pageTitle: String = ""): PendingDownload {
    val raw = option.item
    val captured = BrowserAuth.preferredStream(MediaDetector.all.value.values.flatten(), raw.url)
    val m = captured ?: raw
    // Item 133: "master.m3u8" is not a name; the page title is.
    val page = raw.tabUrl.ifBlank { m.tabUrl }.ifBlank { raw.pageUrl }.ifBlank { m.pageUrl }
    val title = BrowserAuth.readableTitle(group.title, BrowserAuth.readableTitle(raw.title, pageTitle, raw.url, page), m.url, page)
    val headers = BrowserAuth.headers(m.url, m.pageUrl.ifBlank { raw.pageUrl }, BrowserAuth.browserUserAgent())
    val referer = m.pageUrl.ifBlank { raw.pageUrl }
    // Item 158: a name typed in the sheet wins over the automatic one (the extension is added when saving).
    val fileName = MediaGrouping.fileNameFor(title, m.url, option.height)
    return when {
        audioOnly -> PendingDownload(url = m.url, title = title, kind = PendingDownload.Kind.Video, qualityId = "audio:best", referer = referer, headers = headers,
            customName = FileRename.nameBeforeDownload(customName, true, ""))
        m.kind == MediaKind.DIRECT || m.kind == MediaKind.AUDIO -> PendingDownload(
            url = m.url, title = title, kind = PendingDownload.Kind.File,
            fileName = fileName,
            referer = referer, size = option.sizeBytes, headers = headers,
            customName = FileRename.nameBeforeDownload(customName, false, fileName),
        )
        else -> PendingDownload(
            url = m.url, title = title, kind = PendingDownload.Kind.Video,
            qualityId = if (option.height > 0) "h:${option.height}" else "best", referer = referer, headers = headers,
            customName = FileRename.nameBeforeDownload(customName, true, ""),
        )
    }
}

/** Opens the stream in a video player app (VLC, MX Player, ...). */
private fun preview(act: BrowserActivity, pick: MediaPick, onMessage: (String) -> Unit) {
    val m = pick.option.item
    val url = if (m.kind == MediaKind.HLS) m.variants.firstOrNull { it.height == pick.option.height }?.url ?: m.url else m.url
    val type = when (m.kind) {
        MediaKind.HLS -> "application/x-mpegURL"
        MediaKind.DASH -> "application/dash+xml"
        MediaKind.AUDIO -> "audio/*"
        else -> "video/*"
    }
    try {
        act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(url), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        onMessage("No video player app found to preview this.")
    }
}

/** Network-level capture: sees every request from every frame, including players that never touch the DOM. */
internal fun recordRequest(tabId: String, request: WebResourceRequest, pageHost: String, ad: AdBlocker, pageUrl: String) {
    val u = request.url.toString()
    if (!u.startsWith("http")) return
    if (request.isForMainFrame) {
        MediaDetector.clear(tabId)
        if (YtDlp.isSitePage(u) && MediaClassifier.isWatchPage(u)) {
            MediaDetector.add(tabId, DetectedMedia(u, MediaKind.PAGE, MediaClassifier.titleFor(u, ""), u, "page"))
        }
        MediaDetector.offer(tabId, u, u, "", "network")
        return
    }
    if (!request.method.equals("GET", true)) return
    if (MediaClassifier.classify(u) == null) return
    if (ad.isAdUrl(u, pageHost)) return
    val sent = request.requestHeaders?.get("Referer")?.takeIf { it.startsWith("http") }
    val page = sent ?: pageUrl
    // Bug 153: the Referer the player really sent is remembered as the player frame.
    MediaDetector.offer(tabId, u, page, "", "network", frameUrl = sent.orEmpty(), tabUrl = pageUrl)
}

private fun openDownloads(act: BrowserActivity) {
    // Same task, no NEW_TASK: system Back returns to the browser (item 119).
    act.startActivity(Intent(act, com.shekh.bddm.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
}

/** Item 53: Android's print dialog offers "Save as PDF" and lets the user pick the folder. */
private fun saveAsPdf(act: BrowserActivity, title: String) {
    val wv = act.webView ?: return
    val pm = act.getSystemService(android.print.PrintManager::class.java) ?: return
    val name = YtDlp.safeFileName(title).ifBlank { "page" }
    pm.print(name, wv.createPrintDocumentAdapter(name), android.print.PrintAttributes.Builder().build())
}

/** Profile / playlist / channel pages (PC items 90/92): list every video yt-dlp can see. */
private suspend fun findAllOnPage(pageUrl: String, pageTitle: String): Int {
    val list = try { withContext(Dispatchers.IO) { YtDlp.listEntries(pageUrl, referer = pageUrl) } } catch (_: Throwable) { emptyList() }
    list.forEach { (u, title) ->
        PendingQueue.add(PendingDownload(url = u, title = title.ifBlank { u }, subtitle = pageTitle, kind = PendingDownload.Kind.Video, referer = pageUrl))
    }
    return list.size
}

internal fun WebView.cookie(incognito: Boolean) {
    val cm = CookieManager.getInstance()
    cm.setAcceptCookie(true)
    // Third-party cookies are required for embedded players (JW Player, YouTube embeds).
    // History is still not recorded for incognito tabs.
    cm.setAcceptThirdPartyCookies(this, true)
    if (incognito) {
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
    }
    settings.domStorageEnabled = true
}

private fun captureCurrent(act: BrowserActivity, tabId: String) {
    val wv = act.webView ?: return
    val bmp = TabThumbs.capture(wv) ?: return
    TabThumbs.saveThumb(act, tabId, bmp)
}

/** Last resort when nothing was captured: ask yt-dlp whether the page itself holds a video. */
private suspend fun findVideosOnPage(pageUrl: String, pageTitle: String): Boolean {
    if (!pageUrl.startsWith("http")) return false
    return try {
        val info = withContext(Dispatchers.IO) { YtDlp.probe(pageUrl, referer = pageUrl) }
        if (info.formats.isEmpty() && info.title.isBlank()) return false
        PendingQueue.add(
            PendingDownload(
                url = pageUrl,
                title = info.title.ifBlank { pageTitle }.ifBlank { pageUrl },
                subtitle = info.site + if (info.duration.isNotBlank()) " · ${info.duration}" else "",
                kind = PendingDownload.Kind.Video,
                formats = info.formats,
                referer = pageUrl,
            )
        )
        true
    } catch (_: Throwable) { false }
}

/** View id of the frame that holds the current tab's WebView inside the pull-to-refresh layout. */
private const val R_ID_WEB_FRAME = 0x0B0D0126

/** Item 196: what a scanned QR code holds when it is not a web address to open right away. */
@Composable
private fun QrResultDialog(
    result: QrAction,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onSearch: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val blocked = result as? QrAction.Blocked
    val text = result as? QrAction.Text
    val shown = blocked?.text ?: text?.text ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(if (blocked != null) Icons.Default.GppBad else Icons.Default.QrCodeScanner, null) },
        title = { Text(if (blocked != null) "Link not opened" else text!!.kind) },
        text = {
            Column {
                if (blocked != null) {
                    Text("For your safety, BDDM does not open \"" + blocked.scheme + ":\" links from a QR code.",
                        fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                }
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(shown, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                                .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(12.dp))
                    }
                }
            }
        },
        confirmButton = {
            val link = text?.link
            when {
                link != null -> TextButton(onClick = { onOpen(link) }) { Text("Open link") }
                text != null && text.kind == QrResultParser.KIND_TEXT -> TextButton(onClick = { onSearch(text.text) }) { Text("Search") }
                else -> TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = {
            Row {
                val wifiPass = text != null && text.kind == QrResultParser.KIND_WIFI && text.text.contains("Password: ")
                TextButton(onClick = { onCopy(text?.copyValue ?: shown) }) { Text(if (wifiPass) "Copy password" else "Copy") }
                if (text?.link != null && text.kind == QrResultParser.KIND_TEXT) {
                    TextButton(onClick = { onSearch(text.text) }) { Text("Search") }
                }
            }
        },
    )
}
