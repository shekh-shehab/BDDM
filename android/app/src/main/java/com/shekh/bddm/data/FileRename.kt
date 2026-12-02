package com.shekh.bddm.data

import java.io.File

/**
 * Item 158: renaming a downloaded file, and the name typed before a download starts.
 * Pure rules (no Android classes) so they are unit tested.
 */
object FileRename {
    const val MAX_STEM = 90

    sealed class Check {
        /** [stem] is the cleaned name without extension, [fileName] includes the original extension. */
        data class Ok(val stem: String, val fileName: String) : Check()
        data class Bad(val message: String) : Check()
    }

    sealed class Result {
        data class Renamed(val file: File) : Result()
        object Unchanged : Result()
        data class Failed(val message: String) : Result()
    }

    /** True for characters Android file systems (and yt-dlp) do not accept in a name. */
    private fun hasIllegal(s: String) = s.any { it in "\\/:*?\"<>|" || it.isISOControl() }

    /**
     * Cleans what the user typed for a file that already has [original] as its name. The
     * extension of the original is always kept: "Fool Night - Episode 1" or "Fool Night - Episode 1.mp4"
     * both become "Fool Night - Episode 1.mp4". Illegal characters are replaced by spaces.
     */
    fun check(typed: String, original: String): Check {
        val ext = extensionOf(original)
        var t = typed.trim()
        if (t.isEmpty()) return Check.Bad("Type a name.")
        if (ext.isNotEmpty() && t.endsWith(".$ext", ignoreCase = true)) t = t.dropLast(ext.length + 1)
        val stem = YtDlpNames.safe(t).trim().trim('.').take(MAX_STEM).trimEnd('.', ' ')
        if (stem.isEmpty() || stem.all { it == '.' || it == ' ' }) return Check.Bad("Type a name.")
        return Check.Ok(stem, if (ext.isEmpty()) stem else "$stem.$ext")
    }

    /** What would be replaced in [typed] when it is saved; empty when nothing changes. */
    fun changedCharacters(typed: String): String = typed.filter { it in "\\/:*?\"<>|" || it.isISOControl() }.toSet().joinToString(" ")

    fun hasIllegalCharacters(typed: String) = hasIllegal(typed)

    fun extensionOf(name: String): String {
        val e = name.substringAfterLast('.', "")
        return if (e.isNotEmpty() && e.length <= 5 && e.all { it.isLetterOrDigit() } && name.indexOf('.') > 0) e else ""
    }

    /**
     * Renames [file] to [typed] in the same folder. Refuses a name that another file already
     * uses (nothing is overwritten); a change of letter case only is allowed.
     */
    fun rename(file: File, typed: String): Result {
        if (!file.isFile) return Result.Failed("The file is no longer on this phone.")
        val ok = when (val c = check(typed, file.name)) {
            is Check.Bad -> return Result.Failed(c.message)
            is Check.Ok -> c
        }
        if (ok.fileName == file.name) return Result.Unchanged
        val target = File(file.parentFile, ok.fileName)
        val sameFileDifferentCase = target.name.equals(file.name, true) && target.name != file.name
        if (target.exists() && !sameFileDifferentCase) return Result.Failed("A file named \"${ok.fileName}\" already exists here.")
        val done = try { file.renameTo(target) } catch (_: Exception) { false }
        return if (done) Result.Renamed(target) else Result.Failed("Could not rename the file.")
    }

    /**
     * The name for a download that has not started: a typed name for a stream becomes "<name>.<ext>"
     * (any media extension typed is replaced); for a file the original extension is kept.
     * Blank means "use the automatic name".
     */
    fun nameBeforeDownload(typed: String, isVideo: Boolean, originalFileName: String): String {
        if (typed.isBlank()) return ""
        return if (isVideo) YtDlpNames.safe(typed.trim()).trim('.')
        else DownloadNames.forFile(typed, originalFileName.ifBlank { "download" })
    }
}
