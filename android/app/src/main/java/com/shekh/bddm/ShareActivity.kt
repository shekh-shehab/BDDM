package com.shekh.bddm

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.shekh.bddm.browser.BrowserActivity
import com.shekh.bddm.data.HandoffPolicy
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.Downloads
import com.shekh.bddm.data.DownloadNames
import com.shekh.bddm.ui.BDDMTheme
import com.shekh.bddm.ui.HandoffConfirmCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Item 121 / 138: a small translucent confirm dialog for links and files
 * handed over by an external browser. This activity is the direct target of
 * those intents and lives in its own task, so BDDM's main screen and in-app
 * browser are never brought to the front. Start queues the download in the
 * background service and closes the popup, leaving the user in their browser.
 * Ordinary web pages that the user asked BDDM to open are forwarded to the
 * in-app browser without showing this popup.
 */
class ShareActivity : ComponentActivity() {
    private var parsed by mutableStateOf<HandoffPolicy.Parsed?>(null)
    private var folder by mutableStateOf("")
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        folder = BDDMApp.instance.prefs.downloadDirFile().absolutePath
        when (val dest = routeOf(intent)) {
            HandoffPolicy.Route.None -> { finish(); return }
            HandoffPolicy.Route.Browser -> { openInBrowser(intent); return }
            HandoffPolicy.Route.Popup -> applyIntent(intent)
        }
        if (parsed == null) {
            finish()
            return
        }
        setContent {
            val item = parsed
            if (item == null) return@setContent
            BackHandler { cancel() }
            BDDMTheme(BDDMApp.instance.prefs.theme) {
                HandoffConfirmCard(
                    fileName = item.fileName,
                    size = item.size,
                    folder = folder,
                    folders = folderChoices(),
                    freeBytes = { DownloadNames.freeBytes(java.io.File(it)) },
                    onFolder = { folder = it },
                    onStart = { typed -> startDownload(typed) },
                    onCancel = { cancel() },
                    onSendToPc = if (com.shekh.bddm.data.SendToPc.isPaired()) ({ sendToPc() }) else null,
                )
            }
        }
        maybeProbe(parsed)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (val dest = routeOf(intent)) {
            HandoffPolicy.Route.None -> { finish(); return }
            HandoffPolicy.Route.Browser -> { openInBrowser(intent); return }
            HandoffPolicy.Route.Popup -> applyIntent(intent)
        }
        if (parsed == null) finish() else maybeProbe(parsed)
    }

    private fun routeOf(intent: Intent?): HandoffPolicy.Route {
        if (intent == null) return HandoffPolicy.Route.None
        val extras = stringExtras(intent)
        val url = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        return HandoffPolicy.route(
            action = intent.action,
            url = url,
            mime = intent.type,
            isInternalLaunch = intent.getBooleanExtra("com.shekh.bddm.INTERNAL", false),
            extras = extras,
            categories = intent.categories ?: emptySet(),
            scheme = intent.data?.scheme,
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
        )
    }

    /** Open a page in the in-app browser without ever showing the main Downloads screen first. */
    private fun openInBrowser(src: Intent?) {
        val next = Intent(this, BrowserActivity::class.java).apply {
            action = src?.action ?: Intent.ACTION_VIEW
            val d = src?.data
            val typ = src?.type
            when {
                d != null && !typ.isNullOrBlank() -> setDataAndType(d, typ)
                d != null -> data = d
                !typ.isNullOrBlank() -> type = typ
            }
            src?.extras?.let { putExtras(it) }
            putExtra("com.shekh.bddm.INTERNAL", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(next)
        finish()
    }

    private fun applyIntent(intent: Intent?) {
        val extras = stringExtras(intent)
        parsed = HandoffPolicy.parse(
            action = intent?.action,
            dataString = intent?.dataString,
            extraText = intent?.getStringExtra(Intent.EXTRA_TEXT),
            mime = intent?.type ?: intent?.data?.let { contentResolver.getType(it) },
            extras = extras,
        )
    }

    private fun folderChoices(): List<Pair<String, String>> = DownloadNames.folderChoices(
        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS),
        BDDMApp.instance.prefs.downloadDirFile(),
    )

    private fun startDownload(typedName: String = "") {
        if (started) return
        val item = parsed ?: run { finish(); return }
        started = true
        val custom = when {
            typedName.isBlank() -> ""
            item.kind == PendingDownload.Kind.Video -> typedName
            else -> DownloadNames.forFile(typedName, item.fileName)
        }
        val pending = PendingDownload(
            url = item.url,
            title = item.fileName.ifBlank { item.url },
            subtitle = item.url,
            kind = item.kind,
            referer = item.referer,
            fileName = item.fileName,
            size = item.size,
            headers = item.headers,
            dir = if (folder == BDDMApp.instance.prefs.downloadDirFile().absolutePath) "" else folder,
            customName = custom,
        )
        Downloads.startPending(this, pending, later = false)
        finish()
    }

    /** Item 64: send the link to the paired PC instead of downloading it here. */
    private fun sendToPc() {
        if (started) return
        val item = parsed ?: run { finish(); return }
        started = true
        com.shekh.bddm.data.SendToPc.send(this, item.url, title = item.fileName, referer = item.referer, filename = item.fileName)
        finish()
    }

    private fun cancel() {
        finish()
    }

    private fun maybeProbe(item: HandoffPolicy.Parsed?) {
        val cur = item ?: return
        if (cur.size > 0 && cur.fileName.isNotBlank() && cur.fileName.contains('.')) return
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { probe(cur) } ?: return@launch
            if (parsed?.url == cur.url) parsed = fresh
        }
    }

    private fun probe(item: HandoffPolicy.Parsed): HandoffPolicy.Parsed? {
        return try {
            val conn = (URL(item.url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                requestMethod = "HEAD"
                connectTimeout = 4000
                readTimeout = 4000
                item.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            conn.connect()
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_BAD_METHOD || code == 501) {
                conn.disconnect()
                return null
            }
            val len = conn.contentLengthLong
            val name = HandoffPolicy.parseContentDisposition(conn.getHeaderField("Content-Disposition"))
            conn.disconnect()
            item.copy(
                fileName = name?.ifBlank { item.fileName } ?: item.fileName,
                size = if (len > 0) len else item.size,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun stringExtras(intent: Intent?): Map<String, String> {
        val bundle = intent?.extras ?: return emptyMap()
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
