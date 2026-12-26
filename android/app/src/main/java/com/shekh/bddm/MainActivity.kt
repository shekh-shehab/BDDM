package com.shekh.bddm

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.shekh.bddm.browser.BrowserActivity
import com.shekh.bddm.data.*
import com.shekh.bddm.service.DownloadService
import com.shekh.bddm.ui.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        // Item 138: Vivaldi/Kiwi start the saved component with setClassName — often
        // this activity (it used to be the launcher) — and put the file URL in data / EXTRA_TEXT.
        // Switch to the translucent theme and skip all UI so the main screen never appears.
        if (isExternalHandoff(intent)) {
            setTheme(R.style.Theme_BDDM_Handoff)
        }
        super.onCreate(savedInstanceState)
        if (divertHandoff(intent, fromCreate = true)) return
        if (forwardLauncherToBrowser(intent)) return
        BDDMApp.instance.screensCreatedInProcess.incrementAndGet()   // item 187
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AppRoot() }
    }

    override fun onResume() {
        super.onResume()
        // Item 194: re-check for updates when the app comes back (at most once every 6 hours).
        com.shekh.bddm.data.UpdateChecker.onAppVisible()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (divertHandoff(intent, fromCreate = false)) return
        if (forwardLauncherToBrowser(intent)) return
    }

    /**
     * Item 119: an old home-screen shortcut may still name this activity.
     * Open the browser instead. Notifications and the browser's Downloads
     * entry do not carry the LAUNCHER category, so they stay here.
     */
    private fun forwardLauncherToBrowser(intent: Intent?): Boolean {
        if (intent == null) return false
        if (!LaunchPolicy.shouldForwardLauncherToBrowser(
                action = intent.action,
                categories = intent.categories ?: emptySet(),
                url = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT),
                extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
                extras = stringExtras(intent),
                scheme = intent.data?.scheme,
                isInternalLaunch = intent.getBooleanExtra("com.shekh.bddm.INTERNAL", false),
            )
        ) return false
        if (isTaskRoot) {
            startActivity(
                Intent(this, BrowserActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("com.shekh.bddm.INTERNAL", true)
                    .apply {
                        // Item 187: after a full close show the start page; while running keep the current tab.
                        if (LaunchPolicy.iconTap(BDDMApp.instance.screensCreatedInProcess.get()) == LaunchPolicy.IconTap.StartPage) {
                            putExtra(LaunchPolicy.EXTRA_START_PAGE, true)
                        }
                    },
            )
        }
        finish()
        overridePendingTransition(0, 0)
        return true
    }

    /** Browser tab: return to the in-app browser without starting a second copy when it is already underneath. */
    fun leaveToBrowser() {
        if (LaunchPolicy.leaveDownloads(isTaskRoot) == LaunchPolicy.LeaveDownloads.START_BROWSER) {
            startActivity(Intent(this, BrowserActivity::class.java).putExtra("com.shekh.bddm.INTERNAL", true))
        }
        finish()
    }

    /**
     * If this intent is a download handed over by another app, start the confirm
     * popup in its own task and hide this one. Returns true when the main UI
     * must not be shown. Never adds the link to PendingQueue — that would open
     * a sheet the next time the user opens Downloads.
     */
    private fun divertHandoff(intent: Intent?, fromCreate: Boolean): Boolean {
        if (intent == null || !isExternalHandoff(intent)) return false
        // An explicit component launch with a URL (Vivaldi setClassName) is always
        // the popup, never the in-app browser — even if the URL has no extension.
        if (isExplicitManagerHandoff(intent) || routeOf(intent) == HandoffPolicy.Route.Popup) {
            startHandoffActivity(ShareActivity::class.java, intent)
        } else if (routeOf(intent) == HandoffPolicy.Route.Browser) {
            startHandoffActivity(BrowserActivity::class.java, intent, internal = true)
        } else {
            return false
        }
        overridePendingTransition(0, 0)
        moveTaskToBack(true)
        overridePendingTransition(0, 0)
        if (fromCreate) {
            finish()
            overridePendingTransition(0, 0)
        }
        return true
    }

    private fun isExternalHandoff(intent: Intent?): Boolean {
        if (intent == null) return false
        if (isExplicitManagerHandoff(intent)) return true
        val r = routeOf(intent)
        return r == HandoffPolicy.Route.Popup || r == HandoffPolicy.Route.Browser
    }

    private fun isExplicitManagerHandoff(intent: Intent): Boolean {
        val extras = stringExtras(intent)
        return HandoffPolicy.isExplicitComponentHandoff(
            action = intent.action,
            url = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT),
            mime = intent.type,
            isInternalLaunch = intent.getBooleanExtra("com.shekh.bddm.INTERNAL", false),
            extras = extras,
            categories = intent.categories ?: emptySet(),
            scheme = intent.data?.scheme,
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        )
    }

    private fun routeOf(intent: Intent): HandoffPolicy.Route {
        val extras = stringExtras(intent)
        return HandoffPolicy.route(
            action = intent.action,
            url = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT),
            mime = intent.type,
            isInternalLaunch = intent.getBooleanExtra("com.shekh.bddm.INTERNAL", false),
            extras = extras,
            categories = intent.categories ?: emptySet(),
            scheme = intent.data?.scheme,
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        )
    }

    private fun startHandoffActivity(cls: Class<*>, src: Intent, internal: Boolean = false) {
        val next = Intent(this, cls).apply {
            action = src.action
            val d = src.data
            val typ = src.type
            when {
                d != null && !typ.isNullOrBlank() -> setDataAndType(d, typ)
                d != null -> data = d
                !typ.isNullOrBlank() -> type = typ
            }
            src.extras?.let { putExtras(it) }
            if (internal) putExtra("com.shekh.bddm.INTERNAL", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        startActivity(next)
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
}

@Composable
fun AppRoot() {
    val prefs = BDDMApp.instance.prefs
    var tab by remember { mutableStateOf(0) }
    val snapJson by EngineHolder.snap.collectAsState()
    val snap = remember(snapJson) { parseSnap(snapJson) }
    var filter by remember { mutableStateOf("All") }
    var detail by remember { mutableStateOf<Job?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var addInitial by remember { mutableStateOf("") }
    val pending by PendingQueue.items.collectAsState()
    val sheetOpen by PendingQueue.open.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    val host = ctx as? MainActivity
    // When Downloads is the task root (rare: notification without a parent stack),
    // Back should still open the browser instead of leaving the app (item 119).
    // When the browser is underneath, this stays disabled so system Back just finishes.
    BackHandler(enabled = detail == null && !showAdd && !sheetOpen && host?.isTaskRoot == true) {
        host?.leaveToBrowser()
    }

    val currentTheme by prefs.themeFlow.collectAsState()
    BDDMTheme(currentTheme) {
        if (detail != null) {
            DetailScreen(
                job = snap.jobs.firstOrNull { it.id == detail!!.id } ?: detail!!,
                onBack = { detail = null },
                onPause = { EngineHolder.engine?.pause(detail!!.id); EngineHolder.refresh() },
                onResume = {
                    val d = detail!!
                    // Item 208: an older failed Telegram Web download is retried through the Telegram Web tab.
                    if (com.shekh.bddm.data.TelegramStream.isStreamUrl(d.url)) {
                        com.shekh.bddm.browser.TelegramDownloads.start(ctx, d.url, "", d.name, "", d.dir)
                    } else {
                        EngineHolder.engine?.resume(d.id); EngineHolder.refresh()
                    }
                },
                onDelete = { also ->
                    val renamed = com.shekh.bddm.data.RenamedFiles.pathFor(detail!!.id)
                    EngineHolder.engine?.delete(detail!!.id, also)
                    if (renamed != null) {
                        if (also) try { java.io.File(renamed).delete() } catch (_: Exception) {}
                        com.shekh.bddm.data.RenamedFiles.clear(detail!!.id)
                    }
                    EngineHolder.refresh()
                    detail = null
                },
            )
        } else {
            Scaffold(
                containerColor = BDDMTheme.colors.page,
                bottomBar = {
                    val c = BDDMTheme.colors
                    Column {
                        androidx.compose.foundation.layout.Box(
                            Modifier.fillMaxWidth().height(1.dp).background(c.border)
                        )
                        NavigationBar(
                            containerColor = c.surface,
                            tonalElevation = 0.dp,
                        ) {
                            val navColors = NavigationBarItemDefaults.colors(
                                selectedIconColor = c.accent,
                                selectedTextColor = c.accent,
                                indicatorColor = c.accentContainer,
                                unselectedIconColor = c.textSecondary,
                                unselectedTextColor = c.textSecondary,
                            )
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                colors = navColors,
                                icon = { Icon(if (tab == 0) Icons.Filled.Download else Icons.Outlined.Download, null) },
                                label = { Text("Downloads") },
                            )
                            NavigationBarItem(
                                selected = false,
                                onClick = { (ctx as? MainActivity)?.leaveToBrowser() },
                                colors = navColors,
                                icon = { Icon(Icons.Outlined.Language, null) },
                                label = { Text("Browser") },
                            )
                            NavigationBarItem(
                                selected = tab == 2,
                                onClick = { tab = 2 },
                                colors = navColors,
                                icon = { Icon(if (tab == 2) Icons.Filled.Settings else Icons.Outlined.Settings, null) },
                                label = { Text("Settings") },
                            )
                        }
                    }
                }
            ) { pad ->
                androidx.compose.foundation.layout.Box(Modifier.padding(pad)) {
                    when (tab) {
                        2 -> SettingsScreen()
                        else -> DownloadListScreen(
                            snap = snap,
                            filter = filter,
                            onFilter = { filter = it },
                            onOpen = { detail = it },
                            // Item 210: the + button always opens Add download (the search bar it read from was removed).
                            onAdd = { addInitial = ""; showAdd = true },
                        )
                    }
                }
            }
        }
        if (showAdd && !sheetOpen) {
            AddLinkSheet(
                initial = addInitial,
                onDismiss = { showAdd = false },
                onStartFile = { url, later ->
                    showAdd = false
                    Downloads.startHttp(url, later)
                },
                onStartVideo = { item, later ->
                    showAdd = false
                    Downloads.startPending(ctx, item, later)
                },
                onStartEarly = { url, site ->
                    showAdd = false
                    Downloads.startEarly(ctx, url, site)
                },
                onSendToPc = if (com.shekh.bddm.data.SendToPc.isPaired()) ({ url ->
                    showAdd = false
                    com.shekh.bddm.data.SendToPc.send(ctx, url)
                }) else null,
            )
        }
        if (sheetOpen && pending.isNotEmpty()) {
            ConfirmQueueSheet(
                items = pending,
                onChange = { PendingQueue.update(it) },
                onDismiss = { PendingQueue.close() },
                onConfirm = { later ->
                    val selected = pending.filter { it.selected }
                    PendingQueue.close()
                    selected.forEach { item ->
                        Downloads.startPending(ctx, item, later)
                    }
                },
            )
        }
    }
}
