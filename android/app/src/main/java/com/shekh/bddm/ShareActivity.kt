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
import com.shekh.bddm.data.HandoffPolicy
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.Downloads
import com.shekh.bddm.ui.BDDMTheme
import com.shekh.bddm.ui.HandoffConfirmCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Item 121: a small translucent confirm dialog for links and files handed over
 * by an external browser. It lives in its own task so BDDM's main or browser
 * screen is not brought to the front. Start queues the download in the
 * background service and closes the popup, leaving the user in their browser.
 */
class ShareActivity : ComponentActivity() {
    private var parsed by mutableStateOf<HandoffPolicy.Parsed?>(null)
    private var folder by mutableStateOf("")
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        folder = BDDMApp.instance.prefs.downloadDirFile().absolutePath
        applyIntent(intent)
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
                    onStart = { startDownload() },
                    onCancel = { cancel() },
                )
            }
        }
        maybeProbe(parsed)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
        if (parsed == null) finish() else maybeProbe(parsed)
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

    private fun startDownload() {
        if (started) return
        val item = parsed ?: run { finish(); return }
        started = true
        val pending = PendingDownload(
            url = item.url,
            title = item.fileName.ifBlank { item.url },
            subtitle = item.url,
            kind = item.kind,
            referer = item.referer,
            fileName = item.fileName,
            size = item.size,
            headers = item.headers,
        )
        Downloads.startPending(this, pending, later = false)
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
