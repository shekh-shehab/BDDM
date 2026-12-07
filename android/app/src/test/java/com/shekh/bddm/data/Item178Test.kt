package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/** Item 178: "Merging to MP4…" on the card and notification while joining/remuxing. */
class Item178Test {

    @Test
    fun mergerFixupAndRemuxerLinesShowMerging() {
        assertEquals(MergeStatus.MERGING, MergeStatus.fromYtLine(
            "[Merger] Merging formats into \"/sdcard/Download/BDDM/Clip.mp4\""))
        assertEquals(MergeStatus.MERGING, MergeStatus.fromYtLine(
            "[FixupM3u8] Fixing MPEG-TS in MP4 container of \"Clip.mp4\""))
        assertEquals(MergeStatus.MERGING, MergeStatus.fromYtLine(
            "[VideoRemuxer] Remuxing video from mpegts to mp4; Destination: Clip.mp4"))
        assertEquals(MergeStatus.MERGING, MergeStatus.fromYtLine(
            "Merging formats into \"Clip.mp4\""))
    }

    @Test
    fun extractAudioAndBddmLinesStayFinishing() {
        assertEquals(MergeStatus.FINISHING, MergeStatus.fromYtLine(
            "[ExtractAudio] Destination: Song.mp3"))
        assertEquals(MergeStatus.FINISHING, MergeStatus.fromYtLine(
            "[BDDM] Cleaning 2 downloaded part(s)"))
        assertEquals(MergeStatus.FINISHING, MergeStatus.fromYtLine(
            "[BDDM] Removed the fake image headers from the downloaded parts; merging again"))
    }

    @Test
    fun downloadProgressLinesHaveNoPostDownloadStatus() {
        assertEquals("", MergeStatus.fromYtLine(
            "[download]  50.0% of ~ 52.10MiB at  2.10MiB/s ETA 00:20 (frag 32/64)"))
        assertEquals("", MergeStatus.fromYtLine("[hlsnative] Downloading fragment 3 of 9"))
        assertEquals("", MergeStatus.fromYtLine(""))
    }

    @Test
    fun cardShowsMergingWithoutAPercentage() {
        val v = VideoJob(
            id = "v1", url = "https://x/master.m3u8", title = "Clip",
            status = "Downloading", percent = 100f, total = 1_050_000_000,
            message = MergeStatus.MERGING, part = 64, parts = 64, speed = 0.0, eta = 0,
        )
        val t = VideoMeta.text(v)
        assertTrue(t, t.contains("Merging to MP4…"))
        assertFalse(t, t.contains("%"))
        assertFalse(t, t.contains("Part "))
        assertTrue(t, t.startsWith("Video"))
    }

    @Test
    fun cardStillShowsPercentWhileDownloading() {
        val v = VideoJob(
            id = "v1", url = "https://x/master.m3u8", title = "Clip",
            status = "Downloading", percent = 25f, total = 52_000_000,
            message = "", part = 16, parts = 64, speed = 1_048_576.0,
        )
        val t = VideoMeta.text(v)
        assertTrue(t, t.contains("25%"))
        assertTrue(t, t.contains("Part 16 of 64"))
        assertFalse(t, t.contains("Merging to MP4"))
    }

    @Test
    fun cardKeepsFinishingForOtherPostDownloadSteps() {
        val v = VideoJob(
            id = "v1", url = "https://x/a", title = "Song",
            status = "Downloading", format = "audio:best", percent = 100f,
            message = MergeStatus.FINISHING,
        )
        val t = VideoMeta.text(v)
        assertTrue(t, t.contains("Finishing…"))
        assertFalse(t, t.contains("Merging to MP4"))
    }

    @Test
    fun notificationShowsMergingWithoutAPercentage() {
        val r = NotifySummary.build(
            listOf(NotifySummary.Item("Clip.mp4", 1_050_000_000, 1_050_000_000, 0.0, 100f, MergeStatus.MERGING, false, 64, 64)),
            0,
        )
        assertEquals("Clip.mp4", r.title)
        assertEquals(MergeStatus.MERGING, r.text)
        assertEquals(-1, r.percent)
        assertFalse(r.text.contains("%"))
    }

    @Test
    fun notificationStillShowsProgressWhenNotMerging() {
        val r = NotifySummary.build(listOf(NotifySummary.Item("file.zip", 12_897_484, 54_630_605, 2_202_009.0)), 0)
        assertTrue(r.text, r.text.startsWith("23%"))
        assertTrue(r.text, r.text.contains("12.3 MB / 52.1 MB"))
        val connecting = NotifySummary.build(listOf(NotifySummary.Item("x", 0, 0, 0.0, message = MergeStatus.FINISHING)), 0)
        assertTrue(connecting.text, connecting.text.contains("Finishing…"))
    }
}
