package com.shekh.bddm.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class UniqueFileNamesTest {
    private lateinit var dir: File

    @Before
    fun setup() {
        UniqueFileNames.resetForTests()
        dir = createTempDirectory("bddm-names").toFile()
    }

    @After
    fun tearDown() {
        UniqueFileNames.resetForTests()
        dir.deleteRecursively()
    }

    @Test
    fun sameTitleGetsNumberedNames() {
        val a = UniqueFileNames.allocate(dir, "Holiday video.mp4")
        val b = UniqueFileNames.allocate(dir, "Holiday video.mp4")
        val c = UniqueFileNames.allocate(dir, "Holiday video.mp4")
        assertEquals("Holiday video.mp4", a)
        assertEquals("Holiday video (1).mp4", b)
        assertEquals("Holiday video (2).mp4", c)
        assertEquals(3, setOf(a, b, c).size)
    }

    @Test
    fun existingFileOnDiskIsNotReused() {
        File(dir, "clip.mp4").writeText("already there")
        assertEquals("clip (1).mp4", UniqueFileNames.allocate(dir, "clip.mp4"))
    }

    @Test
    fun reservedNameIsNotReusedUntilReleased() {
        val first = UniqueFileNames.allocate(dir, "live.mp4")
        assertEquals("live.mp4", first)
        UniqueFileNames.release(dir, first)
        assertEquals("live.mp4", UniqueFileNames.allocate(dir, "live.mp4"))
    }

    @Test
    fun tokenizedCdnUrlsWithSamePathStillGetUniqueFiles() {
        val title = "Creator stream"
        val urls = listOf(
            "https://cdn.example.com/hls/master.m3u8?hdnea=exp-1~hmac-aaaa",
            "https://cdn.example.com/hls/master.m3u8?hdnea=exp-1~hmac-bbbb",
            "https://cdn.example.com/hls/master.m3u8?token=cccc&sig=dddd",
        )
        val names = urls.map { UniqueFileNames.allocate(dir, UniqueFileNames.suggested(title, it, ext = "mp4")) }
        assertEquals(3, names.toSet().size)
        names.forEach { assertTrue(it.startsWith("Creator stream")) }
    }

    @Test
    fun samePathDifferentIdQueryKeepsTheTitleAndNumbersTheSecondFile() {
        // Item 157: a real title is the file name; no id from the link is glued on.
        val a = UniqueFileNames.suggested("Show", "https://cdn.example.com/get?id=aaa111&token=t1")
        val b = UniqueFileNames.suggested("Show", "https://cdn.example.com/get?id=bbb222&token=t2")
        assertEquals("Show.mp4", a)
        assertEquals("Show.mp4", b)
        assertEquals("Show.mp4", UniqueFileNames.allocate(dir, a))
        assertEquals("Show (1).mp4", UniqueFileNames.allocate(dir, b))
    }

    @Test
    fun differentPathFoldersWithATitleStayDistinctThroughAllocate() {
        val a = UniqueFileNames.suggested("Page", "https://cdn.example.com/transcode/vidAAA/master.m3u8?t=1")
        val b = UniqueFileNames.suggested("Page", "https://cdn.example.com/transcode/vidBBB/master.m3u8?t=2")
        assertEquals("Page.mp4", a)
        assertEquals("Page.mp4", b)
        assertNotEquals(UniqueFileNames.allocate(dir, a), UniqueFileNames.allocate(dir, b))
    }

    @Test
    fun withoutATitleTheIdFromTheLinkStillKeepsDownloadsApart() {
        assertEquals("master vidAAA.mp4", UniqueFileNames.suggested("", "https://cdn.example.com/transcode/vidAAA/master.m3u8?t=1"))
        assertEquals("master vidBBB.mp4", UniqueFileNames.suggested("master.m3u8", "https://cdn.example.com/transcode/vidBBB/master.m3u8?t=2"))
    }

    @Test
    fun tenSameTitleDifferentQueriesAllocateTenNames() {
        val names = (1..10).map { i ->
            val url = "https://media.example.com/playlist.m3u8?policy=x&sig=$i&key=k"
            UniqueFileNames.allocate(dir, UniqueFileNames.suggested("Fansly post", url))
        }
        assertEquals(10, names.toSet().size)
    }

    @Test
    fun distinguisherIgnoresTokensButKeepsIds() {
        assertEquals("", UniqueFileNames.distinguisher("https://cdn.example.com/index.mp4?sig=abc&token=def"))
        assertEquals("xyz789", UniqueFileNames.distinguisher("https://cdn.example.com/index.mp4?id=xyz789&sig=abc"))
        assertEquals("clip42", UniqueFileNames.distinguisher("https://cdn.example.com/v/clip42/master.m3u8?hdnea=tok"))
    }
}
