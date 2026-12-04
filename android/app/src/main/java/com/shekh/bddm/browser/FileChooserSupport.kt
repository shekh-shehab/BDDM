package com.shekh.bddm.browser

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.result.ActivityResultLauncher

/**
 * Item 169: websites that ask for a file or photo (`<input type=file>`) call
 * WebChromeClient.onShowFileChooser. Without an implementation nothing opens.
 * This turns the page's accept list into MIME types for the system picker and
 * makes sure the page's callback is always answered (null when cancelled).
 */
object FileAcceptTypes {
    private val EXT_MIME = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg",
        "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
        "bmp" to "image/bmp", "heic" to "image/heic", "heif" to "image/heif",
        "svg" to "image/svg+xml", "tif" to "image/tiff", "tiff" to "image/tiff",
        "avif" to "image/avif", "ico" to "image/x-icon",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "webm" to "video/webm", "mkv" to "video/x-matroska", "avi" to "video/x-msvideo",
        "3gp" to "video/3gpp", "mpeg" to "video/mpeg", "mpg" to "video/mpeg",
        "mp3" to "audio/mpeg", "wav" to "audio/wav", "ogg" to "audio/ogg",
        "oga" to "audio/ogg", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "flac" to "audio/flac", "opus" to "audio/opus",
        "pdf" to "application/pdf", "txt" to "text/plain", "csv" to "text/csv",
        "html" to "text/html", "htm" to "text/html", "json" to "application/json",
        "xml" to "application/xml", "zip" to "application/zip",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )

    /**
     * Converts WebView's accept types (MIME types such as "image/png", wildcards
     * such as "image/*", or extensions such as ".jpg"; entries may be
     * comma-separated) into a clean list of MIME types for the picker.
     * Returns "*/*" when the page accepts anything or nothing usable.
     */
    fun mimeTypes(acceptTypes: Array<String>?): List<String> {
        val out = LinkedHashSet<String>()
        acceptTypes?.forEach { entry ->
            entry.split(',').forEach { raw ->
                val t = raw.trim().lowercase()
                if (t.isEmpty()) return@forEach
                when {
                    t == "*/*" || t == "*" -> out.add("*/*")
                    t.startsWith(".") -> EXT_MIME[t.substring(1)]?.let { out.add(it) }
                    t.contains('/') -> {
                        val parts = t.split('/')
                        if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) out.add(t)
                    }
                    else -> EXT_MIME[t]?.let { out.add(it) }   // bare extension such as "jpg"
                }
            }
        }
        if (out.isEmpty() || out.contains("*/*")) return listOf("*/*")
        // Drop specific types that a wildcard already covers (image/png next to image/*).
        val wildcards = out.filter { it.endsWith("/*") }.map { it.substringBefore('/') }.toSet()
        return out.filter { it.endsWith("/*") || it.substringBefore('/') !in wildcards }
    }
}

/**
 * Holds the one pending file-chooser callback for the browser and launches the
 * system picker. Shared by every tab, including popup tabs from onCreateWindow,
 * because all tab WebViews are created by createBrowserWebView().
 */
class BrowserFileChooser {
    var launcher: ActivityResultLauncher<Intent>? = null
    private var pending: ValueCallback<Array<Uri>>? = null

    /** Returns true: BDDM handles the chooser (the callback will be answered later). */
    fun show(callback: ValueCallback<Array<Uri>>?, params: WebChromeClient.FileChooserParams?): Boolean {
        if (callback == null) return false
        // A previous request that never finished must be answered, or that page's input stays stuck.
        cancelPending()
        val l = launcher
        if (l == null) {
            callback.onReceiveValue(null)
            return true
        }
        pending = callback
        val multiple = params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val intent = buildPickerIntent(FileAcceptTypes.mimeTypes(params?.acceptTypes), multiple)
        return try {
            l.launch(intent)
            true
        } catch (_: Exception) {
            pending = null
            callback.onReceiveValue(null)
            true
        }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        val cb = pending ?: return
        pending = null
        cb.onReceiveValue(parseResult(resultCode, data))
    }

    fun cancelPending() {
        val cb = pending ?: return
        pending = null
        cb.onReceiveValue(null)
    }

    companion object {
        fun buildPickerIntent(mimeTypes: List<String>, multiple: Boolean): Intent {
            val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeTypes.firstOrNull() ?: "*/*"
                if (mimeTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            return Intent.createChooser(pick, if (multiple) "Choose files" else "Choose a file")
        }

        /** Single pick arrives in data.data, multiple picks in data.clipData. */
        fun parseResult(resultCode: Int, data: Intent?): Array<Uri>? {
            if (resultCode != Activity.RESULT_OK || data == null) return null
            val uris = LinkedHashSet<Uri>()
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
            data.data?.let { uris.add(it) }
            if (uris.isEmpty()) {
                // Fall back to WebView's own parser.
                return try { WebChromeClient.FileChooserParams.parseResult(resultCode, data) } catch (_: Throwable) { null }
            }
            return uris.toTypedArray()
        }
    }
}
