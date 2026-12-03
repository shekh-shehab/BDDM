package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class LinkPasteTest {
    // Shaped like real yt-dlp -J output: YouTube has separate video-only and audio-only streams.
    private val youtubeJson = """
        yt-dlp banner noise
        {"title":"Big Buck Bunny","extractor_key":"Youtube","duration":596.5,
         "thumbnail":"https://i.ytimg.com/vi/x/maxres.jpg",
         "formats":[
          {"format_id":"sb0","ext":"mhtml","vcodec":"none","acodec":"none","height":45,"format_note":"storyboard"},
          {"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","filesize":9000000,"tbr":129},
          {"format_id":"251","ext":"webm","vcodec":"none","acodec":"opus","filesize_approx":7000000},
          {"format_id":"18","ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":360,"filesize":20000000},
          {"format_id":"136","ext":"mp4","vcodec":"avc1","acodec":"none","height":720,"filesize":50000000},
          {"format_id":"247","ext":"webm","vcodec":"vp9","acodec":"none","height":720,"filesize":40000000},
          {"format_id":"137","ext":"mp4","vcodec":"avc1","acodec":"none","height":1080,"tbr":2000}
         ]}
    """.trimIndent()

    // TikTok: combined streams, no filesize, bitrate only.
    private val tiktokJson = """
        {"title":"funny cat","extractor":"TikTok","duration":15,"thumbnail":"https://p16.tiktokcdn.com/a.jpeg",
         "formats":[{"format_id":"h264_540p","vcodec":"h264","acodec":"aac","height":540,"tbr":800},
                    {"format_id":"h264_720p","vcodec":"h264","acodec":"aac","height":720,"tbr":1600}]}
    """.trimIndent()

    @Test fun detectsSupportedSites() {
        assertEquals(LinkPaste.Site.YouTube, LinkPaste.siteOf("https://www.youtube.com/watch?v=abc"))
        assertEquals(LinkPaste.Site.YouTube, LinkPaste.siteOf("https://youtu.be/abc"))
        assertEquals(LinkPaste.Site.YouTube, LinkPaste.siteOf("https://m.youtube.com/shorts/abc"))
        assertEquals(LinkPaste.Site.TikTok, LinkPaste.siteOf("https://vm.tiktok.com/ZM123/"))
        assertEquals(LinkPaste.Site.Instagram, LinkPaste.siteOf("https://www.instagram.com/reel/abc/"))
        assertEquals(LinkPaste.Site.Facebook, LinkPaste.siteOf("https://www.facebook.com/watch/?v=1"))
        assertEquals(LinkPaste.Site.Facebook, LinkPaste.siteOf("https://fb.watch/abc/"))
    }

    @Test fun otherLinksAreNotSocial() {
        assertNull(LinkPaste.siteOf("https://example.com/file.zip"))
        assertNull(LinkPaste.siteOf("https://notyoutube.com/watch?v=1"))
        assertNull(LinkPaste.siteOf("https://youtube.com.evil.org/x"))
        assertNull(LinkPaste.siteOf("not a url"))
        assertFalse(LinkPaste.isSupported("https://vimeo.com/1"))
    }

    @Test fun extractsLinkFromShareText() {
        assertEquals("https://youtu.be/abc", LinkPaste.extract("  Watch this! https://youtu.be/abc  "))
        assertEquals("https://www.tiktok.com/@a/video/1", LinkPaste.extract("www.tiktok.com/@a/video/1"))
        assertNull(LinkPaste.extract("hello"))
        assertNull(LinkPaste.extract(""))
        assertNull(LinkPaste.extract("example.org/page"))
    }

    @Test fun extractsMagnetLinks() {
        val m = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
        assertEquals(m, LinkPaste.extract(m))
        assertEquals(m, LinkPaste.extract("  $m  "))
        val withTracker = "magnet:?xt=urn:btih:abc&tr=https://tracker.example/announce"
        assertEquals(withTracker, LinkPaste.extract(withTracker))
        assertNull(LinkPaste.siteOf(m))
        assertFalse(LinkPaste.isSupported(m))
    }

    @Test fun parseInfoReadsTitleThumbDuration() {
        val i = YtDlp.parseInfo(youtubeJson, "https://youtu.be/x")
        assertEquals("Big Buck Bunny", i.title)
        assertEquals("https://i.ytimg.com/vi/x/maxres.jpg", i.thumb)
        assertEquals("9:56", i.duration)
        assertEquals(596.5, i.durationSec, 0.01)
    }

    @Test fun sizesIncludeAudioForVideoOnlyFormats() {
        val i = YtDlp.parseInfo(youtubeJson, "https://youtu.be/x")
        assertEquals(9_000_000L, i.audioSize)
        val m = i.heights.toMap()
        assertEquals(listOf(1080, 720, 360), i.heights.map { it.first }) // storyboard (45) is ignored
        assertEquals(59_000_000L, m[720])       // biggest 720p video-only + audio
        assertEquals(20_000_000L, m[360])       // combined stream: as is
        // 2000 kbps x 596.5 s = 149,125,000 bytes, plus audio
        assertEquals(149_125_000L + 9_000_000L, m[1080])
    }

    @Test fun tiktokSizesComeFromBitrate() {
        val i = YtDlp.parseInfo(tiktokJson, "https://www.tiktok.com/@a/video/1")
        assertEquals("funny cat", i.title)
        assertEquals("0:15", i.duration)
        assertEquals(listOf(720 to 3_000_000L, 540 to 1_500_000L), i.heights)
        assertEquals(0L, i.audioSize)
    }

    @Test fun choicesListBestFirstThenAudio() {
        val c = LinkPaste.choices(YtDlp.parseInfo(youtubeJson, "https://youtu.be/x"))
        assertEquals(listOf("h:1080", "h:720", "h:360", "audio:best"), c.map { it.id })
        assertEquals("1080p", c[0].title)
        assertTrue(c[1].sizeText.startsWith("About "))
        assertEquals("Audio only (MP3)", c.last().title)
        assertTrue(c.last().isAudio)
    }

    @Test fun choicesFallBackWhenNoResolutionsKnown() {
        val i = YtDlp.parseInfo("""{"title":"x","formats":[]}""", "https://www.instagram.com/p/1/")
        val c = LinkPaste.choices(i)
        assertEquals(listOf("best", "audio:best"), c.map { it.id })
        assertEquals("Size unknown", c[0].sizeText)
        assertEquals("Size unknown", c[1].sizeText)
    }

    @Test fun errorsAreFriendlyEnglish() {
        assertEquals("No internet connection. Check your network and try again.", LinkPaste.friendlyError(null, offline = true))
        assertTrue(LinkPaste.friendlyError("ERROR: [youtube] abc: Private video. Sign in if you've been granted access").contains("private"))
        assertTrue(LinkPaste.friendlyError("ERROR: [youtube] abc: Video unavailable").contains("unavailable"))
        assertTrue(LinkPaste.friendlyError("ERROR: [Instagram] x: Requested content is not available, rate-limit reached or login required").contains("login"))
        assertTrue(LinkPaste.friendlyError("ERROR: [youtube] abc: The uploader has not made this video available in your country").contains("country"))
        assertTrue(LinkPaste.friendlyError("ERROR: Unable to download webpage: <urlopen error [Errno -2] Name or service not known>").contains("internet"))
        assertTrue(LinkPaste.friendlyError("ERROR: Unsupported URL: https://x.com").contains("can't read"))
        assertEquals("Couldn't read this video. Check the link and try again.", LinkPaste.friendlyError("weird failure"))
        assertEquals("Couldn't read this video. Check the link and try again.", LinkPaste.friendlyError(null))
    }

    @Test fun errorsNeverLeakRawYtDlpText() {
        val raw = "ERROR: [youtube] abc: Sign in to confirm you're not a bot. Use --cookies-from-browser"
        val msg = LinkPaste.friendlyError(raw)
        assertFalse(msg.contains("--cookies"))
        assertFalse(msg.contains("ERROR"))
    }

    // Real `yt-dlp -J` output from a TikTok link (trimmed to the fields BDDM reads).
    @Test fun realTikTokOutputGivesPortraitLabels() {
        val json = javaClass.classLoader!!.getResource("tiktok-real-formats.json")!!.readText()
        val i = YtDlp.parseInfo(json, "https://www.tiktok.com/@scout2015/video/6718335390845095173")
        assertEquals("TikTok", i.site)
        assertEquals("0:10", i.duration)
        assertTrue(i.title.startsWith("Scramble up ur name"))
        val c = LinkPaste.choices(i)
        assertEquals(listOf("h:1280", "h:1024", "audio:best"), c.map { it.id })   // download uses the real height
        assertEquals(listOf("720p", "576p", "Audio only (MP3)"), c.map { it.title }) // the user sees 720p / 576p
        assertEquals(2_953_029L, c[1].size)
        assertEquals("About 2.8 MB", c[1].sizeText)
    }
}
