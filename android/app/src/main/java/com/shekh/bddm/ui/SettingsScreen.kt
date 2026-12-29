package com.shekh.bddm.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.AdBlocker
import com.shekh.bddm.data.AutoCleanAfter
import com.shekh.bddm.data.DefaultBrowser
import com.shekh.bddm.data.DefaultBrowserPolicy
import com.shekh.bddm.data.EngineHolder
import com.shekh.bddm.data.OpenPolicy
import com.shekh.bddm.data.UpdateChecker
import com.shekh.bddm.data.YtDlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun SettingsScreen() {
    val c = BDDMTheme.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = BDDMApp.instance.prefs
    var theme by remember { mutableStateOf(prefs.theme) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var networkFallback by remember { mutableStateOf(prefs.networkFallback) }
    var ad by remember { mutableStateOf(prefs.adBlocker) }
    var popups by remember { mutableStateOf(prefs.blockPopups) }
    var trackers by remember { mutableStateOf(prefs.blockTrackers) }
    var autoLists by remember { mutableStateOf(prefs.filterListAutoUpdate) }
    var tabClose by remember { mutableStateOf(prefs.tabAutoClose) }
    var histClear by remember { mutableStateOf(prefs.historyAutoClear) }
    var notify by remember { mutableStateOf(prefs.notifications) }
    var autoUpd by remember { mutableStateOf(prefs.checkUpdates) }
    var folder by remember { mutableStateOf(prefs.downloadDirFile().absolutePath) }
    var parts by remember { mutableStateOf("8") }
    var maxActive by remember { mutableStateOf("3") }
    var limitLabel by remember { mutableStateOf("Unlimited") }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var updateUrl by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            val o = JSONObject(EngineHolder.engine?.settingsJSON() ?: "{}")
            parts = o.optInt("parts", 8).toString()
            maxActive = o.optInt("maxActive", 3).toString()
            val lim = o.optLong("httpDownloadLimit", 0)
            limitLabel = if (lim <= 0) "Unlimited" else "${lim / 1024} KB/s"
            theme = o.optString("theme", theme)
        } catch (_: Exception) {}
    }

    fun pushEngine(vararg pairs: Pair<String, Any?>) {
        EngineHolder.applySettings(pairs.toMap())
    }

    Column(
        Modifier.fillMaxSize()
            .background(c.page)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, color = c.text)
        Text("Appearance, downloads, browser & updates", style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        Spacer(Modifier.height(14.dp))

        SettingsGroupCard(title = "Appearance") {
            Text("Theme", fontWeight = FontWeight.Medium, fontSize = 13.sp, color = c.textSecondary)
            Spacer(Modifier.height(8.dp))
            val options = listOf("dark" to "Dark", "light" to "Light", "system" to "System")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (id, label) ->
                    val selected = theme == id
                    Surface(
                        onClick = {
                            theme = id
                            prefs.theme = id
                            pushEngine("theme" to id)
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) c.accentContainer else c.neutral,
                        border = BorderStroke(1.dp, if (selected) c.accent else c.border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(
                                label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) c.onAccentContainer else c.textSecondary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        PhoneLinkCard()
        Spacer(Modifier.height(12.dp))

        SettingsGroupCard(title = "Storage") {
            Text("Download folder", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = c.neutral,
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(folder, fontSize = 12.sp, color = c.text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "New downloads are saved here, and videos go to the same folder unless you pick another one.",
                fontSize = 12.sp,
                color = c.textSecondary,
            )
        }
        Spacer(Modifier.height(12.dp))

        SettingsGroupCard(title = "Speed & Connections") {
            Text("Speed limit", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
            Text("A limit of 0 is unlimited. Applies to file and video downloads.", fontSize = 12.sp, color = c.textSecondary)
            Spacer(Modifier.height(8.dp))
            val choices = listOf(0L to "Unlimited", 256L * 1024 to "256 KB/s", 512L * 1024 to "512 KB/s", 1024L * 1024 to "1 MB/s", 4L * 1024 * 1024 to "4 MB/s")
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { (bps, label) ->
                    val selected = limitLabel == label
                    Surface(
                        onClick = { limitLabel = label; pushEngine("httpDownloadLimit" to bps) },
                        shape = RoundedCornerShape(99.dp),
                        color = if (selected) c.accentContainer else c.neutral,
                        border = BorderStroke(1.dp, if (selected) c.accent else c.border),
                    ) {
                        Text(
                            label,
                            style = TabularNumeralStyle,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) c.onAccentContainer else c.textSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = parts,
                onValueChange = {
                    parts = it.filter { ch -> ch.isDigit() }.take(2)
                    parts.toIntOrNull()?.let { n -> if (n in 1..32) pushEngine("parts" to n) }
                },
                label = { Text("Parts per download") },
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = maxActive,
                onValueChange = {
                    maxActive = it.filter { ch -> ch.isDigit() }.take(2)
                    maxActive.toIntOrNull()?.let { n -> if (n in 1..10) pushEngine("maxActive" to n) }
                },
                label = { Text("Downloads at the same time (1-10)") },
                supportingText = { Text("Extra downloads wait in the queue and start by themselves.") },
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(12.dp))

        SettingsGroupCard(title = "Ad Blocker & Privacy") {
            Toggle("Ad blocker", "Blocks ads and scripts in the BDDM browser.", ad) {
                ad = it; prefs.adBlocker = it; pushEngine("adBlocker" to it)
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle("Block popups", "Blocks windows that open without a tap. A tap that opens another site still asks first.", popups) {
                popups = it; prefs.blockPopups = it; pushEngine("blockPopups" to it)
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle("Block trackers", null, trackers) {
                trackers = it; prefs.blockTrackers = it; pushEngine("blockTrackers" to it)
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle("Update filter lists automatically", "Daily updates of the lists below (same lists uBlock Origin uses).", autoLists) {
                autoLists = it; prefs.filterListAutoUpdate = it; pushEngine("filterListAutoUpdate" to it)
                if (it) BDDMApp.instance.adBlocker.forceUpdate()
            }
            Spacer(Modifier.height(8.dp))
            Text("Filter lists", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = c.text)
            AdBlocker.LISTS.forEach { l ->
                var on by remember { mutableStateOf(prefs.filterListOn(l.id)) }
                Toggle(l.name, null, on) {
                    on = it; prefs.setFilterListOn(l.id, it)
                    BDDMApp.instance.adBlocker.let { ab -> ab.reloadAsync(); if (it) ab.forceUpdate() }
                }
            }
            Text(BDDMApp.instance.adBlocker.status, fontSize = 12.sp, color = c.textSecondary)
            Text(
                "Network rules only. Page-hiding (cosmetic) and scriptlet rules need a browser extension and are skipped.",
                fontSize = 11.sp,
                color = c.muted,
                modifier = Modifier.padding(top = 2.dp),
            )
            TextButton(onClick = { BDDMApp.instance.adBlocker.forceUpdate(); updateMsg = "Updating filter lists…" }) {
                Text("Update lists now")
            }
        }
        Spacer(Modifier.height(12.dp))

        SettingsGroupCard(title = "Browser & Behavior") {
            // Item 150: make BDDM the phone's default browser.
            var isDefaultBrowser by remember { mutableStateOf(DefaultBrowser.isDefault(ctx)) }
            val roleLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { isDefaultBrowser = DefaultBrowser.isDefault(ctx) }
            val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
            DisposableEffect(lifecycle) {
                val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                    if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) isDefaultBrowser = DefaultBrowser.isDefault(ctx)
                }
                lifecycle.addObserver(obs)
                onDispose { lifecycle.removeObserver(obs) }
            }
            Text("Default browser", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
            Text(DefaultBrowserPolicy.statusText(isDefaultBrowser), fontSize = 12.sp, color = c.textSecondary)
            OutlinedButton(
                onClick = {
                    when (DefaultBrowser.step(ctx)) {
                        DefaultBrowserPolicy.Step.RequestRole -> {
                            val i = DefaultBrowser.roleRequestIntent(ctx)
                            if (i != null) {
                                try { roleLauncher.launch(i) } catch (_: Exception) { DefaultBrowser.openDefaultAppsSettings(ctx) }
                            } else DefaultBrowser.openDefaultAppsSettings(ctx)
                        }
                        else -> DefaultBrowser.openDefaultAppsSettings(ctx)
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            ) { Text(DefaultBrowserPolicy.buttonText(isDefaultBrowser)) }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            var sugg by remember { mutableStateOf(prefs.searchSuggestions) }
            Toggle("Address bar suggestions", "Shows history, bookmarks and Google search suggestions while you type.", sugg) {
                sugg = it; prefs.searchSuggestions = it
            }
            Text("Video engine: " + YtDlp.statusText(), fontSize = 12.sp, color = c.textSecondary, modifier = Modifier.padding(vertical = 4.dp))
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 4.dp))
            TimeChoice("Close unused tabs after", "Tabs you have not used for this long close by themselves. The tab you are on never closes.", tabClose) {
                tabClose = it; prefs.tabAutoClose = it
            }
            TimeChoice("Clear browsing history after", "History older than this is deleted automatically. Bookmarks and downloads are not touched.", histClear) {
                histClear = it; prefs.historyAutoClear = it
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle("Wi-Fi only", "Downloads pause on mobile data and continue on Wi-Fi.", wifiOnly) {
                wifiOnly = it; prefs.wifiOnly = it; pushEngine("wifiOnly" to it); com.shekh.bddm.data.NetworkWatcher.apply()
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle(
                "Auto-switch Wi-Fi and mobile data",
                "In the BDDM browser, retry sites on the other connection if the current one fails. May use mobile data.",
                networkFallback,
            ) {
                networkFallback = it
                prefs.networkFallback = it
                com.shekh.bddm.browser.BrowserNetworkFallback.onSettingChanged(it)
            }
            HorizontalDivider(color = c.border, modifier = Modifier.padding(vertical = 2.dp))
            Toggle("Show notifications", null, notify) {
                notify = it; prefs.notifications = it; pushEngine("notifications" to it)
            }
        }
        Spacer(Modifier.height(12.dp))

        SettingsGroupCard(title = "Updates") {
            Text(
                "This app is BDDM ${BDDMApp.instance.versionName}. Android updates use the android-v tags, not the PC Latest release.",
                fontSize = 12.sp,
                color = c.textSecondary,
            )
            Toggle("Check for updates automatically", null, autoUpd) {
                autoUpd = it; prefs.checkUpdates = it; pushEngine("checkUpdates" to it)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        scope.launch {
                            checking = true
                            val raw = withContext(Dispatchers.IO) {
                                EngineHolder.engine?.checkUpdate(BDDMApp.instance.versionName) ?: "{}"
                            }
                            val o = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                            val newer = o.optBoolean("newer")
                            val ver = o.optString("version")
                            val err = o.optString("error")
                            val apk = OpenPolicy.pickApkUrl(o, android.os.Build.SUPPORTED_ABIS.toList())
                            updateMsg = when {
                                err.isNotBlank() -> err
                                newer -> "BDDM $ver is available"
                                else -> "You're up to date"
                            }
                            updateUrl = apk
                            // Item 194: a newer version found here also shows the Downloads banner.
                            UpdateChecker.onManualResult(raw)
                            checking = false
                        }
                    },
                    enabled = !checking,
                    shape = RoundedCornerShape(12.dp),
                ) { Text(if (checking) "Checking…" else "Check now") }
                Spacer(Modifier.width(8.dp))
                if (updateUrl != null) {
                    Button(
                        onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateUrl))) },
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Install") }
                }
            }
            updateMsg?.let { Text(it, modifier = Modifier.padding(top = 8.dp), fontSize = 13.sp, color = c.text) }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "BDDM ${BDDMApp.instance.versionName}  ·  shekh-shehab/BDDM",
            style = TabularNumeralStyle,
            fontSize = 11.sp,
            color = c.muted,
        )
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun SettingsGroupCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = BDDMTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Text(
            title.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = c.muted,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
        )
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(c.surface)
                .border(1.dp, c.border, RoundedCornerShape(16.dp))
                .padding(16.dp),
            content = content,
        )
    }
}

@Composable
private fun Toggle(title: String, subtitle: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = BDDMTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = c.textSecondary)
        }
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeChoice(title: String, subtitle: String, value: AutoCleanAfter, onPick: (AutoCleanAfter) -> Unit) {
    val c = BDDMTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
        Text(subtitle, fontSize = 12.sp, color = c.textSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            AutoCleanAfter.values().forEach { o ->
                val selected = o == value
                Surface(
                    onClick = { onPick(o) },
                    shape = RoundedCornerShape(99.dp),
                    color = if (selected) c.accentContainer else c.neutral,
                    border = BorderStroke(1.dp, if (selected) c.accent else c.border),
                ) {
                    Text(
                        o.label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) c.onAccentContainer else c.textSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
