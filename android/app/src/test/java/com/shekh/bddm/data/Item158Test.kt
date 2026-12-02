package com.shekh.bddm.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** Item 158: naming a download before it starts, and renaming a finished file. */
class Item158Test {
    private lateinit var dir: File

    @Before fun setup() { dir = createTempDirectory("bddm-158").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun make(name: String): File = File(dir, name).also { it.writeText("data-$name") }

    // ---- validation ----

    @Test fun theOriginalExtensionIsAlwaysKept() {
        assertEquals("Fool Night - Episode 1.mp4", (FileRename.check("Fool Night - Episode 1", "x.mp4") as FileRename.Check.Ok).fileName)
        assertEquals("Fool Night - Episode 1.mp4", (FileRename.check("Fool Night - Episode 1.mp4", "x.mp4") as FileRename.Check.Ok).fileName)
        assertEquals("Fool Night - Episode 1.MP4", (FileRename.check("Fool Night - Episode 1.mp4", "x.MP4") as FileRename.Check.Ok).fileName)
        assertEquals("Ep 1.5 finale.mp4", (FileRename.check("Ep 1.5 finale", "x.mp4") as FileRename.Check.Ok).fileName)
        assertEquals("notes", (FileRename.check("notes", "README") as FileRename.Check.Ok).fileName)
    }

    @Test fun illegalCharactersAreReplacedAndBlankOrDotNamesAreRefused() {
        val ok = FileRename.check("a/b:c*d?\"e<f>g|h\\i", "x.mp4") as FileRename.Check.Ok
        assertEquals("a b c d e f g h i.mp4", ok.fileName)
        assertTrue(FileRename.check("   ", "x.mp4") is FileRename.Check.Bad)
        assertTrue(FileRename.check("...", "x.mp4") is FileRename.Check.Bad)
        assertTrue(FileRename.check("//", "x.mp4") is FileRename.Check.Bad)
        assertTrue(FileRename.check(".mp4", "x.mp4") is FileRename.Check.Bad)
        assertEquals("/ :", FileRename.changedCharacters("a/b:c"))
        assertEquals("", FileRename.changedCharacters("Fool Night - Episode 1"))
    }

    @Test fun veryLongNamesAreCut() {
        val ok = FileRename.check("x".repeat(300), "a.mp4") as FileRename.Check.Ok
        assertEquals(FileRename.MAX_STEM, ok.stem.length)
    }

    // ---- renaming a finished file ----

    @Test fun renameMovesTheRealFileAndKeepsItsContent() {
        val f = make("Fool Night 127d7571d04dc09c.mp4")
        val r = FileRename.rename(f, "Fool Night - Episode 1") as FileRename.Result.Renamed
        assertEquals("Fool Night - Episode 1.mp4", r.file.name)
        assertEquals(dir, r.file.parentFile)
        assertFalse(f.exists())
        assertEquals("data-Fool Night 127d7571d04dc09c.mp4", r.file.readText())
    }

    @Test fun renameRefusesToOverwriteAnotherFile() {
        val a = make("a.mp4"); val b = make("b.mp4")
        val r = FileRename.rename(a, "b")
        assertTrue(r is FileRename.Result.Failed)
        assertTrue((r as FileRename.Result.Failed).message.contains("already exists"))
        assertTrue(a.exists()); assertEquals("data-b.mp4", b.readText())
    }

    @Test fun sameNameIsNoChangeAndMissingFileFails() {
        val a = make("a.mp4")
        assertEquals(FileRename.Result.Unchanged, FileRename.rename(a, "a"))
        assertEquals(FileRename.Result.Unchanged, FileRename.rename(a, "a.mp4"))
        a.delete()
        assertTrue(FileRename.rename(a, "z") is FileRename.Result.Failed)
        assertTrue(FileRename.rename(make("q.mp4"), "") is FileRename.Result.Failed)
    }

    @Test fun onlyTheLetterCaseCanChange() {
        val a = make("fool night.mp4")
        val r = FileRename.rename(a, "Fool Night") as FileRename.Result.Renamed
        assertEquals("Fool Night.mp4", r.file.name)
        assertTrue(dir.list()!!.contains("Fool Night.mp4"))
    }

    // ---- naming before the download ----

    @Test fun streamNamesGetTheirExtensionFromTheDownloadFlow() {
        val typed = FileRename.nameBeforeDownload("Fool Night - Episode 1", true, "")
        assertEquals("Fool Night - Episode 1", typed)
        assertEquals("Fool Night - Episode 1.mp4", DownloadNames.withExtension(typed, "mp4"))
        assertEquals("Fool Night - Episode 1.mp3", DownloadNames.withExtension(typed, "mp3"))
        assertEquals("Fool Night - Episode 1.mp4", DownloadNames.withExtension("Fool Night - Episode 1.mkv", "mp4"))
    }

    @Test fun fileNamesKeepTheirExtensionAndBlankMeansAutomatic() {
        assertEquals("My trip.mp4", FileRename.nameBeforeDownload("My trip", false, "clip 720p.mp4"))
        assertEquals("My trip.mp4", FileRename.nameBeforeDownload("My trip.mp4", false, "clip 720p.mp4"))
        assertEquals("", FileRename.nameBeforeDownload("  ", false, "clip.mp4"))
        assertEquals("", FileRename.nameBeforeDownload("", true, ""))
    }

    @Test fun aTypedNameIsUsedAsTheFileNameAndStillGetsANumberIfTaken() {
        UniqueFileNames.resetForTests()
        make("My trip.mp4")
        val wanted = DownloadNames.withExtension(FileRename.nameBeforeDownload("My trip", true, ""), "mp4")
        assertEquals("My trip (1).mp4", UniqueFileNames.allocate(dir, wanted))
        UniqueFileNames.resetForTests()
    }
}
