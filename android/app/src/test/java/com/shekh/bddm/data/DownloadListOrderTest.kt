package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class DownloadListOrderTest {

    @Test
    fun mixesVideosAndFilesNewestFirst() {
        val olderVideo = video("v-old", started = 1_000L)
        val newerFile = file("f-new", started = "2026-12-04T09:00:00+06:00")
        val midVideo = video("v-mid", started = fileStartedMillis("2026-12-04T08:00:00+06:00"))
        val olderFile = file("f-old", started = "2026-12-04T03:00:00Z") // 09:00 UTC+6 minus 6h = 03:00Z is same as 09:00+06; use earlier
        val earlyFile = file("f-early", started = "2026-12-03T12:00:00+06:00")

        val rows = mergeDownloadsByStarted(
            listOf(olderVideo, midVideo),
            listOf(earlyFile, newerFile),
        )
        assertEquals(
            listOf("f-new", "video-v-mid", "f-early", "video-v-old"),
            rows.map { it.listKey },
        )
        assertEquals(fileStartedMillis("2026-12-04T09:00:00+06:00"), fileStartedMillis("2026-12-04T03:00:00Z"))
        // olderFile is the same instant as newerFile; the list key is the tie-break.
        val tied = mergeDownloadsByStarted(emptyList(), listOf(newerFile, olderFile))
        assertEquals(listOf("f-new", "f-old"), tied.map { it.listKey })
    }

    @Test
    fun laterFileSitsAboveAnOlderVideo() {
        // The bug: every video was drawn above every file, even if the file was newer.
        val video = video("fool-night", started = 1_700_000_000_000L)
        val laterFile = file("later-pdf", started = "2023-11-15T12:00:00Z")
        // 2023-11-15 is after 1_700_000_000_000 ms (2023-11-14T22:13:20Z).
        val rows = mergeDownloadsByStarted(listOf(video), listOf(laterFile))
        assertEquals(listOf("later-pdf", "video-fool-night"), rows.map { it.listKey })
        assertTrue(rows[0] is DownloadRow.File)
        assertTrue(rows[1] is DownloadRow.Video)
    }

    @Test
    fun progressUpdatesDoNotReorder() {
        val v = video("v1", started = 2000L, percent = 10f, status = "Downloading")
        val f = file("f1", started = "1970-01-01T00:00:01Z", status = "Downloading", done = 10, size = 100)
        val before = mergeDownloadsByStarted(listOf(v), listOf(f)).map { it.listKey }
        val vMoved = v.copy(percent = 90f, speed = 1_000_000.0, total = 50_000_000)
        val fMoved = f.copy(done = 90, speed = 500_000.0, status = "Downloading")
        val after = mergeDownloadsByStarted(listOf(vMoved), listOf(fMoved)).map { it.listKey }
        assertEquals(listOf("video-v1", "f1"), before)
        assertEquals(before, after)
    }

    @Test
    fun missingTimestampsStayAtTheOldestEnd() {
        val dated = video("new", started = 5_000L)
        val oldVideo = video("old-video", started = 0L)
        val blankFile = file("old-file", started = "")
        val badFile = file("bad-file", started = "not-a-date")
        val rows = mergeDownloadsByStarted(listOf(dated, oldVideo), listOf(blankFile, badFile))
        assertEquals("video-new", rows.first().listKey)
        assertEquals(0L, rows.drop(1).map { it.addedAt }.distinct().single())
        // Tie-break by list key keeps old items in a stable order.
        assertEquals(listOf("video-new", "bad-file", "old-file", "video-old-video"), rows.map { it.listKey })
    }

    @Test
    fun oldSavedVideosWithoutStartedSortLastAndStayStable() {
        val old = """[{"id":"legacy","url":"u","title":"Old clip","status":"Done","file":"/d/V.mp4","percent":100}]"""
        val legacy = VideoJobs.fromJson(old).single()
        assertEquals(0L, legacy.started)
        val newer = video("fresh", started = 10L)
        val first = mergeDownloadsByStarted(listOf(legacy, newer), emptyList()).map { it.listKey }
        val again = mergeDownloadsByStarted(listOf(legacy.copy(percent = 100f), newer.copy(percent = 50f)), emptyList()).map { it.listKey }
        assertEquals(listOf("video-fresh", "video-legacy"), first)
        assertEquals(first, again)
    }

    @Test
    fun videoStartedIsPreservedInJson() {
        val j = video("keep", started = 1_234_567_890L)
        val back = VideoJobs.fromJson(VideoJobs.toJson(listOf(j))).single()
        assertEquals(1_234_567_890L, back.started)
    }

    @Test
    fun emptyListsStayEmpty() {
        assertTrue(mergeDownloadsByStarted(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun sameTimestampUsesStableListKeyOrder() {
        val t = 9_000L
        val rfc = "1970-01-01T00:00:09Z"
        assertEquals(t, fileStartedMillis(rfc))
        val rows = mergeDownloadsByStarted(
            listOf(video("b", started = t), video("a", started = t)),
            listOf(file("z", started = rfc), file("m", started = rfc)),
        )
        assertEquals(listOf("m", "video-a", "video-b", "z"), rows.map { it.listKey })
        // Same inputs again, even shuffled, produce the same order.
        val again = mergeDownloadsByStarted(
            listOf(video("a", started = t), video("b", started = t)),
            listOf(file("m", started = rfc), file("z", started = rfc)),
        )
        assertEquals(rows.map { it.listKey }, again.map { it.listKey })
    }

    private fun video(id: String, started: Long, percent: Float = 0f, status: String = "Done"): VideoJob {
        return VideoJob(id = id, url = "https://example.com/$id", title = id, status = status, percent = percent, started = started)
    }

    private fun file(
        id: String,
        started: String,
        status: String = "Done",
        done: Long = 1,
        size: Long = 1,
    ): Job {
        return Job(
            id = id,
            url = "https://example.com/$id",
            name = id,
            dir = "/d",
            size = size,
            done = done,
            speed = 0.0,
            eta = -1,
            status = status,
            error = "",
            message = "",
            started = started,
            finished = "",
            kind = "",
            segs = null,
        )
    }
}
