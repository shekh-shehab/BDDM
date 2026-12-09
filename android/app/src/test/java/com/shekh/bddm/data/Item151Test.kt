package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Item 151: the early download button while video details are still loading. */
class Item151Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun youtubeOffersBestUpTo1080p() {
        val o = EarlyDownload.offer(LinkPaste.Site.YouTube)
        assertEquals("Download 1080p", o.title)
        assertEquals("res:1080", o.qualityId)
    }

    @Test fun otherSitesOfferBestQuality() {
        for (s in listOf(LinkPaste.Site.Instagram, LinkPaste.Site.TikTok, LinkPaste.Site.Facebook)) {
            val o = EarlyDownload.offer(s)
            assertEquals("Download best quality", o.title)
            assertEquals("best", o.qualityId)
            assertTrue(o.hint.contains(s.label))
        }
    }

    @Test fun selectorsStayTheSameAsBefore() {
        assertEquals("bv*+ba/b", EarlyDownload.selector("best"))
        assertEquals("bv*+ba/b", EarlyDownload.selector(""))
        assertEquals("bv*[height<=720]+ba/b[height<=720]/bv*+ba/b", EarlyDownload.selector("h:720"))
        assertEquals("137+ba/137/bv*+ba/b", EarlyDownload.selector("137"))
    }

    @Test fun earlyYoutubeUsesShorterSideSoVerticalShortsStayFullHd() {
        assertEquals("bv*+ba/b", EarlyDownload.selector("res:1080"))
        assertEquals("res:1080", EarlyDownload.sortOrder("res:1080"))
        assertNull(EarlyDownload.sortOrder("best"))
        assertNull(EarlyDownload.sortOrder("h:1080"))
        assertNull(EarlyDownload.sortOrder("res:abc"))
        assertNull(EarlyDownload.sortOrder("res:0"))
    }

    @Test fun earlyDownloadUsesAPlainNameFromTheLinkUntilTheTitleArrives() {
        val name = UniqueFileNames.suggested("", "https://www.tiktok.com/@scout2015/video/6718335390845095173", ext = "mp4")
        assertFalse(name.startsWith("http"))
        assertTrue(name.endsWith(".mp4"))
    }

    @Test fun finishedFileIsRenamedToTheRealTitle() {
        val dir = tmp.newFolder()
        val f = java.io.File(dir, "watch aqz-KE-bpKQ.mp4").apply { writeText("x") }
        val r = EarlyDownload.renameFinished(f, "Big Buck Bunny", "https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        assertNotNull(r)
        assertEquals("Big Buck Bunny.mp4", r!!.name)
        assertTrue(r.isFile)
        assertFalse(f.exists())
    }

    @Test fun renameNeverOverwritesAnotherFile() {
        val dir = tmp.newFolder()
        java.io.File(dir, "Big Buck Bunny.mp4").writeText("other")
        val f = java.io.File(dir, "watch aqz-KE-bpKQ.mp4").apply { writeText("mine") }
        val r = EarlyDownload.renameFinished(f, "Big Buck Bunny", "https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        assertNotNull(r)
        assertEquals("Big Buck Bunny (1).mp4", r!!.name)
        assertEquals("other", java.io.File(dir, "Big Buck Bunny.mp4").readText())
        assertEquals("mine", r.readText())
    }

    @Test fun noTitleOrMissingFileMeansNoRename() {
        val dir = tmp.newFolder()
        val f = java.io.File(dir, "clip.mp4").apply { writeText("x") }
        assertNull(EarlyDownload.renameFinished(f, "  ", "https://x.com/clip"))
        assertNull(EarlyDownload.renameFinished(java.io.File(dir, "gone.mp4"), "Title", "https://x.com/clip"))
        assertTrue(f.exists())
    }

    @Test fun titleIllegalCharactersAreCleaned() {
        val dir = tmp.newFolder()
        val f = java.io.File(dir, "video abc.mp4").apply { writeText("x") }
        val r = EarlyDownload.renameFinished(f, "What? A/B: \"test\"", "https://www.instagram.com/reel/abc/")
        assertNotNull(r)
        assertFalse(r!!.name.any { it in "\\/:*?\"<>|" })
        assertTrue(r.name.endsWith(".mp4"))
    }

    @Test fun pendingTitleSurvivesSaveAndLoad() {
        val j = VideoJob(id = "v1", url = "https://youtu.be/x", title = "watch x", titlePending = true, infoTitle = "Real")
        val back = VideoJobs.fromJson(VideoJobs.toJson(listOf(j))).single()
        assertTrue(back.titlePending)
        assertEquals("Real", back.infoTitle)
        val old = VideoJobs.fromJson("""[{"id":"v2","url":"u","title":"t","status":"Done"}]""").single()
        assertFalse(old.titlePending)
        assertEquals("", old.infoTitle)
    }
}
