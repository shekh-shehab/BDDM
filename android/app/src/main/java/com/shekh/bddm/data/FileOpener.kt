package com.shekh.bddm.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/** Item 125: open a finished download in the phone's default app for its type. */
object FileOpener {
    const val NO_APP = "No app can open this file"
    const val MISSING = "The file is no longer on this phone"

    /** MIME types Android's own table misses or gets wrong. */
    private val extra = mapOf(
        "mkv" to "video/x-matroska", "webm" to "video/webm", "mp4" to "video/mp4", "m4v" to "video/mp4",
        "mov" to "video/quicktime", "ts" to "video/mp2t", "3gp" to "video/3gpp", "flv" to "video/x-flv", "avi" to "video/x-msvideo",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "opus" to "audio/ogg", "ogg" to "audio/ogg",
        "flac" to "audio/flac", "wav" to "audio/wav",
        "apk" to "application/vnd.android.package-archive", "pdf" to "application/pdf", "zip" to "application/zip",
        "rar" to "application/vnd.rar", "7z" to "application/x-7z-compressed", "txt" to "text/plain",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
        "epub" to "application/epub+zip", "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "srt" to "application/x-subrip", "vtt" to "text/vtt", "torrent" to "application/x-bittorrent",
    )

    /** Pure: MIME for a file name; [system] is Android's table (null in unit tests). */
    fun mimeFor(name: String, system: ((String) -> String?)? = null): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "*/*"
        return extra[ext] ?: system?.invoke(ext) ?: "*/*"
    }

    fun intentFor(ctx: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val mime = mimeFor(file.name) { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Opens [path]; returns null on success or a short English message to show. */
    fun open(ctx: Context, path: String, toast: Boolean = true): String? {
        val msg = try {
            val f = File(path)
            if (path.isBlank() || !f.isFile) MISSING
            else {
                ctx.startActivity(intentFor(ctx, f))
                null
            }
        } catch (_: ActivityNotFoundException) {
            NO_APP
        } catch (_: IllegalArgumentException) {
            // FileProvider cannot share this folder.
            NO_APP
        } catch (_: SecurityException) {
            NO_APP
        }
        if (msg != null && toast) Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        return msg
    }
}
