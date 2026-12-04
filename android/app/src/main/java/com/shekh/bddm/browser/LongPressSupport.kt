package com.shekh.bddm.browser

import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.AdBlocker
import com.shekh.bddm.data.DownloadTabPolicy
import com.shekh.bddm.data.FilterEngine
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.PendingQueue
import com.shekh.bddm.data.UniqueFileNames
import java.io.File

/** Items 171 / 172: what a long press landed on. */
data class LongPressTarget(
    val tabId: String,
    val imageUrl: String?,
    val linkUrl: String?,
)

object LongPressSupport {
    private const val RESOLVE_TIMEOUT_MS = 700L

    /**
     * Installs the long-press handler on a tab WebView (every tab, including popups,
     * is created by createBrowserWebView). Only image / link hits are consumed, so a
     * long press on plain text still starts normal text selection.
     */
    fun attach(wv: WebView, act: BrowserActivity, tabId: String) {
        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val target = LongPressMenu.targetFor(hit.type)
            if (target == LongPressMenu.Target.None) return@setOnLongClickListener false
            val extra = hit.extra
            resolve(wv, target, extra) { image, link ->
                if (image != null || link != null) {
                    act.ui.onLongPress(LongPressTarget(tabId, image, link))
                }
            }
            true
        }
    }

    private class Reply(val apply: (android.os.Bundle) -> Unit) : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            apply(msg.data)
        }
    }

    private fun resolve(
        wv: WebView,
        target: LongPressMenu.Target,
        extra: String?,
        done: (image: String?, link: String?) -> Unit,
    ) {
        if (target == LongPressMenu.Target.Image && !extra.isNullOrBlank()) {
            done(extra, null); return
        }
        if (target == LongPressMenu.Target.Link && !extra.isNullOrBlank()) {
            done(null, extra); return
        }
        // Image inside a link (or a hit without extra): ask for the anchor href and the image src.
        var hrefUrl: String? = null
        var hrefSrc: String? = null
        var imageRef: String? = null
        var gotHref = false
        var gotImage = false
        var finished = false
        val main = Handler(Looper.getMainLooper())
        fun finish() {
            if (finished) return
            finished = true
            val (image, link) = LongPressMenu.resolve(target, extra, hrefUrl, hrefSrc, imageRef)
            done(image, link)
        }
        fun maybeFinish() { if (gotHref && gotImage) finish() }
        try {
            wv.requestFocusNodeHref(Message.obtain(Reply { b ->
                hrefUrl = b.getString("url"); hrefSrc = b.getString("src"); gotHref = true; maybeFinish()
            }))
        } catch (_: Throwable) { gotHref = true }
        if (target == LongPressMenu.Target.Image || target == LongPressMenu.Target.ImageLink) {
            try {
                wv.requestImageRef(Message.obtain(Reply { b ->
                    imageRef = b.getString("url"); gotImage = true; maybeFinish()
                }))
            } catch (_: Throwable) { gotImage = true }
        } else {
            gotImage = true
        }
        main.postDelayed({ finish() }, RESOLVE_TIMEOUT_MS)
        maybeFinish()
    }

    // ---------------------------------------------------------------- actions

    /** "Download image" / "Download link": the same confirmation sheet the browser's DownloadListener uses. */
    fun download(act: BrowserActivity, tabId: String, url: String, image: Boolean) {
        if (LongPressMenu.isBlob(url)) {
            act.ui.snack(if (image) "This image can't be downloaded yet." else "This file is created inside the page, so BDDM can't download it.")
            return
        }
        if (LongPressMenu.isData(url)) {
            saveDataUrl(act, url, image)
            return
        }
        if (!LongPressMenu.isHttp(url)) {
            act.ui.snack("BDDM can't download this link.")
            return
        }
        val t = act.store.tabs.find { it.id == tabId }
        val name = LongPressMenu.suggestedFileName(url, null, image)
        val headers = HashMap<String, String>()
        try {
            headers["User-Agent"] = FilterEngine.chromeLikeUa(android.webkit.WebSettings.getDefaultUserAgent(act))
        } catch (_: Throwable) {}
        try { CookieManager.getInstance().getCookie(url)?.let { if (it.isNotBlank()) headers["Cookie"] = it } } catch (_: Throwable) {}
        val host = AdBlocker.hostOf(url) ?: ""
        val referer = t?.url?.takeIf { it.startsWith("http") && !DownloadTabPolicy.isLikelyDownloadUrl(it) } ?: ""
        PendingQueue.add(
            PendingDownload(
                url = url,
                title = name,
                subtitle = host,
                kind = PendingDownload.Kind.File,
                referer = referer,
                fileName = name,
                headers = headers,
                sourceTabId = tabId,
            )
        )
        act.ui.onDownload(tabId)
    }

    /** data: URL (for example a Google Images thumbnail): decode and save it into the download folder. */
    private fun saveDataUrl(act: BrowserActivity, url: String, image: Boolean) {
        val parsed = LongPressMenu.parseDataUrl(url)
        if (parsed == null || parsed.bytes.isEmpty()) {
            act.ui.snack(if (image) "This image couldn't be saved." else "This file couldn't be saved.")
            return
        }
        Thread {
            val wanted = LongPressMenu.suggestedFileName(url, parsed.mime, image)
            val saved = try {
                writeToDownloadDir(act, wanted, parsed.bytes, parsed.mime)
            } catch (_: Throwable) { null }
            Handler(Looper.getMainLooper()).post {
                if (saved != null) act.ui.snack("Saved $saved") else act.ui.snack(if (image) "This image couldn't be saved." else "This file couldn't be saved.")
            }
        }.start()
    }

    private fun writeToDownloadDir(act: BrowserActivity, wanted: String, bytes: ByteArray, mime: String): String? {
        val dir = BDDMApp.instance.prefs.downloadDirFile()
        try {
            dir.mkdirs()
            val name = UniqueFileNames.allocate(dir, wanted)
            UniqueFileNames.release(dir, name)
            File(dir, name).writeBytes(bytes)
            try { MediaScannerConnection.scanFile(act.applicationContext, arrayOf(File(dir, name).absolutePath), null, null) } catch (_: Exception) {}
            return name
        } catch (_: Exception) {
            // No direct access to the public Download folder (Android 11+): use MediaStore.
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = act.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, wanted)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BDDM")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // MediaStore may rename on conflict: read back the final name.
            val finalName = try {
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null }
            return finalName ?: wanted
        }
        return null
    }
}

// ---------------------------------------------------------------- sheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LongPressSheet(
    target: LongPressTarget,
    onDownloadImage: (String) -> Unit,
    onOpenImage: (String) -> Unit,
    onCopyImage: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onCopyLink: (String) -> Unit,
    onDownloadLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 12.dp).navigationBarsPadding()) {
            val image = target.imageUrl
            val link = target.linkUrl
            if (image != null) {
                SheetHeader(Icons.Default.Image, if (link != null) "Image" else null, image)
                SheetRow(Icons.Default.Download, "Download image") { onDownloadImage(image) }
                SheetRow(Icons.Default.OpenInNew, "Open image in new tab") { onOpenImage(image) }
                SheetRow(Icons.Default.ContentCopy, "Copy image link") { onCopyImage(image) }
            }
            if (image != null && link != null) HorizontalDivider(Modifier.padding(vertical = 6.dp))
            if (link != null) {
                SheetHeader(Icons.Default.Link, if (image != null) "Link" else null, link)
                SheetRow(Icons.Default.OpenInNew, "Open in new tab") { onOpenLink(link) }
                SheetRow(Icons.Default.ContentCopy, "Copy link") { onCopyLink(link) }
                SheetRow(Icons.Default.Download, "Download link") { onDownloadLink(link) }
            }
        }
    }
}

@Composable
private fun SheetHeader(icon: ImageVector, label: String?, url: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            if (label != null) {
                Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                LongPressMenu.headerText(url),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(20.dp))
        Text(text, fontSize = 16.sp)
    }
}
