package com.shekh.bddm.data

import java.net.URI

/**
 * Item 115: pasting a YouTube / TikTok / Instagram / Facebook link in Add URL reads the
 * video details with yt-dlp and lets the user pick a quality. This file holds the pure
 * logic (link detection, quality choices, plain-English errors) so it can be tested.
 */
object LinkPaste {
    enum class Site(val label: String) { YouTube("YouTube"), TikTok("TikTok"), Instagram("Instagram"), Facebook("Facebook") }

    /** What the Add URL sheet shows below the link field. */
    sealed interface State {
        object Idle : State
        object Loading : State
        data class Ready(val info: VideoInfo, val site: Site, val choices: List<Choice>) : State
        data class Failed(val message: String) : State
    }

    data class Choice(
        val id: String,          // value for PendingDownload.qualityId ("h:1080", "audio:best", "best")
        val title: String,       // "1080p"
        val sizeText: String,    // "About 52.1 MB" or "Size unknown"
        val height: Int,
        val isAudio: Boolean,
        val size: Long,
    )

    private val HOSTS: List<Pair<String, Site>> = listOf(
        "youtube.com" to Site.YouTube, "youtu.be" to Site.YouTube, "youtube-nocookie.com" to Site.YouTube,
        "tiktok.com" to Site.TikTok,
        "instagram.com" to Site.Instagram, "instagr.am" to Site.Instagram,
        "facebook.com" to Site.Facebook, "fb.watch" to Site.Facebook, "fb.com" to Site.Facebook,
    )

    /** The first http(s) link in whatever was typed or pasted (share text like "Look! https://… wow" works). */
    fun extract(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        com.shekh.bddm.data.extractUrl(t)?.let { return it }
        val bare = Regex("""^(?:www\.|m\.|vm\.|vt\.)?[a-z0-9-]+(?:\.[a-z0-9-]+)+/\S*""", RegexOption.IGNORE_CASE).find(t)?.value
        return bare?.let { "https://$it".takeIf { u -> siteOf(u) != null } }
    }

    fun siteOf(url: String): Site? {
        val host = try { URI(url.trim()).host?.lowercase() } catch (_: Exception) { null } ?: return null
        return HOSTS.firstOrNull { (h, _) -> host == h || host.endsWith(".$h") }?.second
    }

    fun isSupported(url: String) = siteOf(url) != null

    /** Quality choices: best first, one row per resolution with an approximate size, then audio only. */
    fun choices(info: VideoInfo): List<Choice> {
        val out = ArrayList<Choice>()
        for ((h, size) in info.heights.sortedByDescending { it.first }) {
            if (h <= 0) continue
            out.add(Choice("h:$h", "${info.shortSides[h] ?: h}p", sizeText(size), h, false, size))
        }
        if (out.isEmpty()) out.add(Choice("best", "Best available", "Size unknown", 0, false, 0))
        out.add(Choice("audio:best", "Audio only (MP3)", sizeText(info.audioSize), 0, true, info.audioSize))
        return out
    }

    fun sizeText(bytes: Long): String = if (bytes > 0) "About ${formatBytes(bytes)}" else "Size unknown"

    /** A short English reason for a failed lookup. [raw] is yt-dlp's message (may be null/long). */
    fun friendlyError(raw: String?, offline: Boolean = false): String {
        if (offline) return "No internet connection. Check your network and try again."
        val m = (raw ?: "").lowercase()
        return when {
            m.contains("private video") || m.contains("this video is private") || m.contains("is private") ->
                "This video is private, so BDDM can't download it."
            m.contains("confirm your age") || m.contains("age-restricted") || m.contains("age restricted") ->
                "This video is age-restricted and needs a signed-in account. BDDM can't download it."
            m.contains("in your country") || m.contains("geo restrict") || m.contains("geo-restrict") ||
                m.contains("blocked it in your country") ->
                "This video isn't available in your country."
            m.contains("not a bot") || m.contains("sign in to confirm") ->
                "The site asked for a sign-in check before sharing this video. Try again in a few minutes."
            m.contains("login required") || m.contains("log in") || m.contains("rate-limit") || m.contains("rate limit") ||
                m.contains("requested content is not available") || m.contains("empty media response") ->
                "This video needs a login, is private, or the site is limiting requests. BDDM can't download it right now."
            m.contains("video unavailable") || m.contains("unavailable") || m.contains("has been removed") ||
                m.contains("no longer available") || m.contains("been terminated") || m.contains("does not exist") ||
                m.contains("not available") || m.contains("http error 404") || m.contains("deleted") ->
                "This video is unavailable. It may have been removed or made private."
            m.contains("unable to download webpage") || m.contains("name resolution") || m.contains("unknownhost") ||
                m.contains("unable to resolve") || m.contains("network is unreachable") || m.contains("timed out") ||
                m.contains("timeout") || m.contains("connection reset") || m.contains("connection refused") ||
                m.contains("failed to connect") || m.contains("no address associated") || m.contains("urlopen error") ->
                "Couldn't reach the site. Check your internet connection and try again."
            m.contains("unsupported url") ->
                "BDDM can't read this link. Make sure it points to a single video."
            m.contains("not ready") ->
                "The video engine is still starting. Try again in a moment."
            else -> "Couldn't read this video. Check the link and try again."
        }
    }
}
