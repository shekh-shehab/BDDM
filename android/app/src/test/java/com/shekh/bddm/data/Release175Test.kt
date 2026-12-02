package com.shekh.bddm.data

import com.shekh.bddm.service.DownloadService
import com.shekh.bddm.service.StartStatus
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Android 1.7.5: items 122-126, 132-137, 141, 143. */
class Release175Test {
    private fun realHlsLines(): List<String> =
        javaClass.classLoader!!.getResourceAsStream("ytdlp-hls-progress.txt")!!.bufferedReader().readLines()

    // ---- 135 / 132: real yt-dlp HLS output (64 parts, -N 12) ----

    @Test
    fun parsesFragmentsAndEstimateFromRealOutput() {
        val parsed = realHlsLines().mapNotNull { YtProgressParser.parse(it) }
        assertTrue(parsed.size > 600)
        val withFrag = parsed.filter { it.fragCount > 0 }
        assertTrue(withFrag.isNotEmpty())
        assertTrue(withFrag.all { it.fragCount == 64 && it.fragIndex in 0..64 })
        assertTrue(withFrag.all { it.estimated })
        val last = parsed.last()
        assertEquals(100f, last.percent, 0.01f)
        assertFalse(last.estimated)
    }

    @Test
    fun fragmentLineVariants() {
        assertEquals(15 to 120, YtProgressParser.fragments("[download]  12.0% of ~ 5.00MiB at 1.00MiB/s ETA 00:10 (frag 15/120)"))
        assertEquals(3 to 9, YtProgressParser.fragments("[hlsnative] Downloading fragment 3 of 9"))
        assertNull(YtProgressParser.fragments("[download] 50% of 10MiB"))
    }

    @Test
    fun sizeStaysStableOnRealHlsOutput() {
        val parsed = realHlsLines().mapNotNull { YtProgressParser.parse(it) }.filter { it.totalBytes > 0 }
        val raw = parsed.map { it.totalBytes }.distinct()
        val st = SizeStabilizer()
        val shown = parsed.map { st.update(it.totalBytes, it.estimated, it.fragIndex, it.fragCount) }.filter { it > 0 }
        val changes = shown.zipWithNext().count { (a, b) -> a != b }
        // yt-dlp printed hundreds of different guesses (16.6 -> 23.2 -> 17.8 -> 21.9 MiB ...).
        assertTrue("raw guesses: ${raw.size}", raw.size > 100)
        assertTrue("shown changed $changes times", changes <= 3)
        // The final exact size wins.
        assertEquals(parsed.last().totalBytes, shown.last())
    }

    @Test
    fun stabilizerRules() {
        val s = SizeStabilizer()
        assertEquals(0L, s.update(50_000_000, true, 1, 100))           // too early to guess
        assertEquals(52_000_000L, s.update(52_345_678, true, 5, 100))   // rounded guess
        assertEquals(52_000_000L, s.update(55_000_000, true, 6, 100))   // average 53.7 MB: small change ignored
        assertEquals(66_000_000L, s.update(90_000_000, true, 7, 100))   // average 65.8 MB: big change accepted
        assertEquals(68_123_456L, s.update(68_123_456, false))          // exact size always wins
        assertEquals(52_000_000L, SizeStabilizer.round2(52_345_678))
    }

    @Test
    fun hlsPercentNeverGoesBackwards() {
        assertEquals(3.6f, VideoProgress.percent(3.6f, 3.5f, 64), 0.001f)
        assertEquals(4.6f, VideoProgress.percent(3.6f, 4.6f, 64), 0.001f)
        // Plain downloads (video then audio) may restart at 0.
        assertEquals(0f, VideoProgress.percent(100f, 0f, 0), 0.001f)
    }

    @Test
    fun listShowsPartXofN() {
        val v = VideoJob(id = "v1", url = "https://x/master.m3u8", title = "Clip", status = "Downloading",
            percent = 25f, total = 52_000_000, totalEstimated = true, part = 16, parts = 64, speed = 1_048_576.0)
        val t = VideoMeta.text(v)
        assertTrue(t, t.contains("Part 16 of 64"))
        assertTrue(t, t.contains("12.4 MB / ~49.6 MB"))
        assertFalse(VideoMeta.text(v.copy(status = "Done", file = "/d/Clip.mp4")).contains("Part"))
    }

    // ---- 137 ----
    @Test
    fun concurrentFragmentsInRange() {
        assertTrue(YtDlp.CONCURRENT_FRAGMENTS in 8..16)
    }

    // ---- 122 ----
    @Test
    fun notificationShowsDoneOverTotal() {
        val r = NotifySummary.build(listOf(NotifySummary.Item("file.zip", 12_897_484, 54_630_605, 2_202_009.0)), 0)
        assertEquals("file.zip", r.title)
        assertTrue(r.text, r.text.contains("12.3 MB / 52.1 MB"))
        assertTrue(r.text, r.text.startsWith("23%"))
        assertTrue(r.text, r.text.contains("left"))
    }

    @Test
    fun notificationForStreamsAndUnknownSizes() {
        val hls = NotifySummary.build(listOf(NotifySummary.Item("Clip", 10_485_760, 52_428_800, 0.0, 20f, "", true, 13, 64)), 0)
        assertTrue(hls.text, hls.text.contains("10.0 MB / ~50.0 MB"))
        assertTrue(hls.text, hls.text.contains("Part 13 of 64"))
        val unknown = NotifySummary.build(listOf(NotifySummary.Item("a.bin", 3_145_728, 0, 0.0)), 0)
        assertTrue(unknown.text, unknown.text.contains("3.0 MB"))
        assertEquals(-1, unknown.percent)
        val two = NotifySummary.build(listOf(NotifySummary.Item("a", 1_048_576, 2_097_152, 0.0), NotifySummary.Item("b", 1_048_576, 2_097_152, 0.0)), 1)
        assertEquals("Downloading 2 files", two.title)
        assertTrue(two.text, two.text.contains("2.0 MB / 4.0 MB") && two.text.contains("1 queued"))
        assertEquals("Connecting…", NotifySummary.build(listOf(NotifySummary.Item("x", 0, 0, 0.0)), 0).text)
    }

    // ---- 123 ----
    @Test
    fun startingNotificationNamesTheFile() {
        val s = StartStatus.forKick("movie.mp4", null)
        assertEquals(StartStatus.STARTING_TITLE, s.title)
        assertEquals("movie.mp4", s.text)
        assertEquals(1, s.active) // shows the moving progress bar right away
        val last = DownloadService.Status("a.zip", "10%", 10, 1, 0)
        assertEquals(last, StartStatus.forKick(null, last))
        assertEquals("Starting…", StartStatus.forKick("", null).title)
    }

    // ---- 125 ----
    @Test
    fun mimeTypes() {
        assertEquals("video/mp4", FileOpener.mimeFor("Clip.MP4"))
        assertEquals("video/x-matroska", FileOpener.mimeFor("a.mkv"))
        assertEquals("audio/mpeg", FileOpener.mimeFor("song.mp3"))
        assertEquals("application/vnd.android.package-archive", FileOpener.mimeFor("BDDM.apk"))
        assertEquals("application/pdf", FileOpener.mimeFor("doc.pdf"))
        assertEquals("application/x-foo", FileOpener.mimeFor("x.foo") { if (it == "foo") "application/x-foo" else null })
        assertEquals("*/*", FileOpener.mimeFor("noext"))
        assertEquals("*/*", FileOpener.mimeFor("weird.qqq"))
    }

    // ---- 133 ----
    @Test
    fun genericStreamNamesUsePageTitle() {
        assertEquals("Black Clover Episode 12", BrowserAuth.readableTitle("master.m3u8", "Black Clover Episode 12", "https://cdn.x/hls/master.m3u8"))
        assertEquals("Black Clover Episode 12", BrowserAuth.readableTitle("index.m3u8", "Black Clover Episode 12"))
        assertEquals("Trip Video", BrowserAuth.readableTitle("playlist.m3u8", "Trip Video"))
        assertEquals("Nice clip", BrowserAuth.readableTitle("Nice clip", "Page", "https://cdn.x/master.m3u8"))
        assertEquals("Video", BrowserAuth.readableTitle("master.m3u8", "", "https://cdn.x/master.m3u8"))
        assertEquals("holiday", BrowserAuth.readableTitle("", "", "https://cdn.x/holiday.mp4"))
        assertTrue(BrowserAuth.isGenericStreamName("master.m3u8"))
        assertTrue(BrowserAuth.isGenericStreamName("chunklist_b1200000.m3u8"))
        assertTrue(BrowserAuth.isGenericStreamName("video.mp4"))
        assertTrue(BrowserAuth.isGenericStreamName("index"))
        assertFalse(BrowserAuth.isGenericStreamName("My holiday video"))
        assertFalse(BrowserAuth.isGenericStreamName("holiday.mp4"))
        assertEquals("Black Clover Episode 12.mp4", UniqueFileNames.suggested(
            BrowserAuth.readableTitle("master.m3u8", "Black Clover Episode 12"), "https://cdn.x/hls/master.m3u8"))
    }

    // ---- 134 ----
    @Test
    fun detectedSheetDetailLine() {
        val v = DetectedMedia("https://cdn.x/master.m3u8", MediaKind.HLS, "master.m3u8", "https://site/p", "network",
            durationSec = 205.0, probed = true,
            variants = listOf(MediaVariant("https://cdn.x/1080.m3u8", 1920, 1080, 5_000_000)))
        val opt = QualityOption(v, 1080, 128_000_000, "1080p")
        val g = MediaGroup("k", "master.m3u8", MediaKind.HLS, "", 205.0, listOf(opt), 0)
        assertEquals("1920×1080 · 3:25 · ≈ 122.1 MB", MediaGrouping.detailLine(g, opt))
        val bare = QualityOption(v.copy(variants = emptyList(), probed = false), 0, 0, "")
        assertEquals("Resolution unknown · Length unknown · Checking size…",
            MediaGrouping.detailLine(g.copy(durationSec = 0.0), bare))
        val direct = QualityOption(v.copy(kind = MediaKind.DIRECT, variants = emptyList(), width = 1280, height = 720), 720, 10_485_760, "720p")
        assertEquals("1280×720 · 3:25 · 10.0 MB", MediaGrouping.detailLine(g.copy(kind = MediaKind.DIRECT), direct))
    }

    // ---- 136 ----
    @Test
    fun preDownloadNamesAndFolders() {
        assertEquals("report.pdf", DownloadNames.forFile("report", "file123.pdf"))
        assertEquals("report.v2.zip", DownloadNames.forFile("report.v2.zip", "a.zip"))
        assertEquals("a.zip", DownloadNames.forFile("   ", "a.zip"))
        assertEquals("My clip.mp4", DownloadNames.withExtension("My clip.webm", "mp4"))
        assertEquals("Song.mp3", DownloadNames.withExtension("Song", "mp3"))
        assertEquals("file name.zip", DownloadNames.fromUrl("https://x.com/a/file%20name.zip?x=1"))
        val dl = File("/storage/emulated/0/Download")
        val docs = File("/storage/emulated/0/Documents")
        val choices = DownloadNames.folderChoices(dl, docs, File(dl, "BDDM"))
        assertEquals("/storage/emulated/0/Download/BDDM", choices.first().first)
        assertEquals("Download/BDDM", choices.first().second)
        assertTrue(choices.any { it.second == "Documents/BDDM" })
        val custom = DownloadNames.folderChoices(dl, docs, File("/storage/emulated/0/Movies/Mine"))
        assertEquals("Movies/Mine", custom.first().second)
        assertTrue(DownloadNames.freeBytes(File(System.getProperty("java.io.tmpdir"), "no/such/dir")) > 0)
        assertTrue(com.shekh.bddm.ui.PreDownloadCheck.notEnoughSpace(10, 5))
        assertFalse(com.shekh.bddm.ui.PreDownloadCheck.notEnoughSpace(0, 5))
        assertFalse(com.shekh.bddm.ui.PreDownloadCheck.canStart(" ", 1, 5))
        assertTrue(com.shekh.bddm.ui.PreDownloadCheck.canStart("a", 1, 5))
    }

    // ---- 124 / 126 ----
    @Test
    fun pullRefreshOnlyAtTopAndNotInsideScrollingBoxes() {
        assertFalse(PullRefreshPolicy.childCanScrollUp(0, false, 30))
        assertTrue(PullRefreshPolicy.childCanScrollUp(10, false, 500))      // page scrolled down
        assertTrue(PullRefreshPolicy.childCanScrollUp(0, true, 500))        // inner box scrolled / page handles pull
        assertTrue(PullRefreshPolicy.childCanScrollUp(0, null, 40))         // waiting for the page's answer
        assertFalse(PullRefreshPolicy.childCanScrollUp(0, null, 400))       // no answer: allow
        assertFalse(PullRefreshPolicy.childCanScrollUp(0, null, 0, atTouchDown = true))
        assertTrue(PullRefreshPolicy.childCanScrollUp(0, false, 500, editingAddress = true))
        assertTrue(PullRefreshPolicy.childCanScrollUp(0, false, 500, fullscreen = true))
        assertTrue(PullRefreshPolicy.progressVisible(10))
        assertFalse(PullRefreshPolicy.progressVisible(100))
    }

    // ---- 143 ----
    @Test
    fun probeCacheKeysYoutubeByVideoId() {
        val id = "yt:jNQXAC9IVRw"
        assertEquals(id, ProbeCache.key("https://www.youtube.com/watch?v=jNQXAC9IVRw"))
        assertEquals(id, ProbeCache.key("https://m.youtube.com/watch?feature=share&v=jNQXAC9IVRw#t=3"))
        assertEquals(id, ProbeCache.key("https://youtu.be/jNQXAC9IVRw?si=abc"))
        assertEquals(id, ProbeCache.key("https://www.youtube.com/shorts/jNQXAC9IVRw"))
        assertEquals("https://www.tiktok.com/@a/video/1", ProbeCache.key("https://www.tiktok.com/@a/video/1#x"))
    }

    @Test
    fun probeCacheReusesAndExpires() {
        var now = 0L
        val c = ProbeCache<String>(ttlMs = 1000, clock = { now })
        val runs = AtomicInteger()
        assertEquals("A", c.getOrLoad("https://youtu.be/jNQXAC9IVRw") { runs.incrementAndGet(); "A" })
        assertEquals("A", c.getOrLoad("https://www.youtube.com/watch?v=jNQXAC9IVRw") { runs.incrementAndGet(); "B" })
        assertEquals(1, runs.get())
        now = 2000
        assertEquals("C", c.getOrLoad("https://youtu.be/jNQXAC9IVRw") { runs.incrementAndGet(); "C" })
        assertEquals(2, runs.get())
        // Empty results are not cached.
        c.getOrLoad("https://x/a", keep = { it.isNotEmpty() }) { "" }
        assertNull(c.get("https://x/a"))
        // Errors are not cached.
        try { c.getOrLoad("https://x/b") { throw IllegalStateException("boom") }; fail() } catch (_: IllegalStateException) {}
        assertEquals("ok", c.getOrLoad("https://x/b") { "ok" })
    }

    @Test
    fun parallelProbesShareOneRun() {
        val c = ProbeCache<String>()
        val runs = AtomicInteger()
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        val futures = (1..4).map {
            pool.submit<String> {
                c.getOrLoad("https://m.youtube.com/watch?v=jNQXAC9IVRw") { runs.incrementAndGet(); gate.await(5, TimeUnit.SECONDS); "info" }
            }
        }
        Thread.sleep(200)
        gate.countDown()
        assertTrue(futures.all { it.get(5, TimeUnit.SECONDS) == "info" })
        assertEquals(1, runs.get())
        pool.shutdown()
    }
}
