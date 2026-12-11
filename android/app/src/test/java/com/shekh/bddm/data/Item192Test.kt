package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Item 192: "Clear finished" removes finished downloads from the list and never deletes files. */
class Item192Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun job(id: String, status: String, dir: File) = Job(
        id = id, url = "https://example.com/$id", name = "$id.bin", dir = dir.absolutePath,
        size = 100, done = 100, speed = 0.0, eta = -1, status = status, error = "", message = "",
        started = "2026-12-11T10:00:00+06:00", finished = "", kind = "http", segs = null,
    )

    private fun video(id: String, status: String, file: File, message: String = "") =
        VideoJob(id = id, url = "https://example.com/v/$id", title = id, status = status, file = file.absolutePath, message = message)

    private fun saved(name: String): File = tmp.newFile(name).apply { writeText("saved $name") }

    /** Stand-in for the engine's list: Delete(id, true) would delete the file, Delete(id, false) only removes the entry. */
    private class FakeEngine(jobs: List<Job>) {
        val list = jobs.toMutableList()
        val calls = mutableListOf<Pair<String, Boolean>>()
        fun delete(id: String, deleteFile: Boolean) {
            calls += id to deleteFile
            val j = list.first { it.id == id }
            list.remove(j)
            if (deleteFile) File(j.dir, j.name).delete()
        }
    }

    @Test
    fun finishedRegularDownloadsAreRemovedFromTheList() {
        val dir = tmp.newFolder("dl")
        val jobs = listOf(job("done1", "Done", dir), job("err1", "Error", dir), job("done2", "Done", dir))
        val engine = FakeEngine(jobs)
        val r = ClearFinished.clear(jobs, emptyList(), engine::delete) { }
        assertEquals(0, engine.list.size)
        assertEquals(3, r.files)
        assertEquals(0, r.videos)
        assertEquals(3, r.total)
    }

    @Test
    fun savedFilesOfRegularDownloadsStayOnDisk() {
        val dir = tmp.newFolder("dl")
        val a = File(dir, "done1.bin").apply { writeText("a") }
        val b = File(dir, "err1.bin").apply { writeText("b") }
        val jobs = listOf(job("done1", "Done", dir), job("err1", "Error", dir))
        val engine = FakeEngine(jobs)
        ClearFinished.clear(jobs, emptyList(), engine::delete) { }
        assertTrue(engine.calls.isNotEmpty())
        assertTrue("every removal must be list-only (deleteFile = false)", engine.calls.all { !it.second })
        assertTrue(a.exists()); assertEquals("a", a.readText())
        assertTrue(b.exists()); assertEquals("b", b.readText())
    }

    @Test
    fun activePausedQueuedAndPendingRegularDownloadsStay() {
        val dir = tmp.newFolder("dl")
        val jobs = listOf(
            job("downloading", "Downloading", dir),
            job("queued", "Queued", dir),
            job("paused", "Paused", dir),
            job("pending", "Pending", dir),
            job("done", "Done", dir),
        )
        val engine = FakeEngine(jobs)
        val r = ClearFinished.clear(jobs, emptyList(), engine::delete) { }
        assertEquals(listOf("downloading", "queued", "paused", "pending"), engine.list.map { it.id })
        assertEquals(listOf("done" to false), engine.calls)
        assertEquals(1, r.total)
    }

    @Test
    fun finishedVideoJobsAreRemovedAndTheirFilesStay() {
        val f1 = saved("video1.mp4")
        val f2 = saved("video2.mp4")
        val f3 = saved("video3.mp4")
        val videos = listOf(video("v-done", "Done", f1), video("v-err", "Error", f2), video("v-cancel", "Cancelled", f3))
        val store = videos.toMutableList()
        // Same as VideoJobs.remove: drops the entry from the list only.
        val r = ClearFinished.clear(emptyList(), videos, { _, _ -> fail("no regular downloads here") }) { id ->
            store.removeAll { it.id == id }
        }
        assertTrue(store.isEmpty())
        assertEquals(3, r.videos)
        for (f in listOf(f1, f2, f3)) { assertTrue(f.exists()); assertTrue(f.readText().startsWith("saved")) }
    }

    @Test
    fun runningQueuedAndInterruptedVideoJobsStay() {
        val f = saved("keep.mp4")
        val videos = listOf(
            video("v-downloading", "Downloading", f),
            video("v-queued", "Queued", f),
            video("v-interrupted", "Error", f, message = VideoJobs.INTERRUPTED),
            video("v-done", "Done", f),
        )
        val removed = mutableListOf<String>()
        val r = ClearFinished.clear(emptyList(), videos, { _, _ -> }) { removed += it }
        assertEquals(listOf("v-done"), removed)
        assertEquals(1, r.videos)
    }

    @Test
    fun videoJobsRemoveDropsOnlyTheEntryAndKeepsTheFile() {
        // The real store used by the app (no Android context in unit tests, so nothing is persisted).
        val f = saved("real-store.mp4")
        VideoJobs.add(video("t192-done", "Done", f))
        VideoJobs.add(video("t192-running", "Downloading", f))
        try {
            ClearFinished.clear(emptyList(), VideoJobs.jobs.value.filter { it.id.startsWith("t192-") }, { _, _ -> }) { VideoJobs.remove(it) }
            assertNull(VideoJobs.get("t192-done"))
            assertNotNull(VideoJobs.get("t192-running"))
            assertTrue(f.exists())
        } finally {
            VideoJobs.remove("t192-done")
            VideoJobs.remove("t192-running")
        }
    }

    @Test
    fun mixedListClearsOnlyFinishedOfBothKinds() {
        val dir = tmp.newFolder("dl")
        val vf = saved("mix.mp4")
        val jobs = listOf(job("f-done", "Done", dir), job("f-paused", "Paused", dir), job("f-err", "Error", dir))
        val videos = listOf(video("v-done", "Done", vf), video("v-queued", "Queued", vf), video("v-cancel", "Cancelled", vf))
        val engine = FakeEngine(jobs)
        val removedVideos = mutableListOf<String>()
        assertEquals(4, ClearFinished.count(jobs, videos))
        val r = ClearFinished.clear(jobs, videos, engine::delete) { removedVideos += it }
        assertEquals(listOf("f-paused"), engine.list.map { it.id })
        assertEquals(listOf("v-done", "v-cancel"), removedVideos)
        assertEquals(4, r.total)
        assertTrue(vf.exists())
    }

    @Test
    fun nothingFinishedMeansNothingToClear() {
        val dir = tmp.newFolder("dl")
        val jobs = listOf(job("a", "Downloading", dir), job("b", "Paused", dir))
        val videos = listOf(video("c", "Queued", saved("c.mp4")))
        assertEquals(0, ClearFinished.count(jobs, videos))
        val engine = FakeEngine(jobs)
        val r = ClearFinished.clear(jobs, videos, engine::delete) { fail("nothing to remove") }
        assertEquals(0, r.total)
        assertTrue(engine.calls.isEmpty())
        assertEquals(2, engine.list.size)
    }

    @Test
    fun oneFailingRemovalDoesNotStopTheOthers() {
        val dir = tmp.newFolder("dl")
        val jobs = listOf(job("x", "Done", dir), job("y", "Done", dir))
        val seen = mutableListOf<String>()
        ClearFinished.clear(jobs, emptyList(), { id, _ -> seen += id; if (id == "x") throw IllegalStateException("gone") }) { }
        assertEquals(listOf("x", "y"), seen)
    }
}
