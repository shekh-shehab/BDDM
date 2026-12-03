package com.shekh.bddm.data

fun extractUrl(text: String): String? {
    val r = Regex("""https?://[^\s<>"']+""")
    return r.find(text)?.value?.trimEnd('.', ',', ')', ']')
}

/** First magnet URI in [text], including any http(s) trackers inside it. */
fun extractMagnet(text: String): String? {
    val r = Regex("""magnet:\?[^\s<>"']+""", RegexOption.IGNORE_CASE)
    val raw = r.find(text)?.value?.trimEnd('.', ',', ')', ']') ?: return null
    val q = raw.indexOf(":?")
    if (q < 0) return null
    return "magnet:?" + raw.substring(q + 2)
}

/**
 * First web or magnet link. A magnet that contains http(s) trackers is returned
 * as one magnet, not as the tracker URL. Otherwise a web link wins, matching
 * the share-sheet path.
 */
fun extractUrlOrMagnet(text: String): String? {
    val magnet = extractMagnet(text)
    val url = extractUrl(text)
    if (magnet != null && url != null && magnet.contains(url)) return magnet
    return url ?: magnet
}

fun isMagnet(text: String): Boolean = text.trim().startsWith("magnet:", ignoreCase = true)
