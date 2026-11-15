// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.files

import app.openscanner.core.data.files.StorageClassifier.Kind
import app.openscanner.core.model.StorageBreakdown
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The storage manager's sort of files into kinds, read back from the names `FileStore` writes (FR-LIB-013). */
class StorageClassifierTest {
    private lateinit var root: File

    @Before
    fun makeFolder() {
        root = Files.createTempDirectory("storage-classifier").toFile()
    }

    @After
    fun removeFolder() {
        root.deleteRecursively()
    }

    @Test
    fun anOriginalCaptureIsAnOriginal() {
        assertEquals(Kind.ORIGINAL, StorageClassifier.kindOf("pages/p1/original.jpg"))
        assertEquals(Kind.ORIGINAL, StorageClassifier.kindOf("pages/p1/original.png"))
    }

    @Test
    fun aRenderAndAThumbnailAreCache() {
        assertEquals(Kind.CACHE, StorageClassifier.kindOf("pages/p1/render_abc123.webp"))
        assertEquals(Kind.CACHE, StorageClassifier.kindOf("pages/p1/thumb.webp"))
    }

    @Test
    fun theOcrAndTableResultsAreText() {
        assertEquals(Kind.TEXT, StorageClassifier.kindOf("pages/p1/ocr.json"))
        assertEquals(Kind.TEXT, StorageClassifier.kindOf("pages/p1/table.json"))
    }

    @Test
    fun aVersionSnapshotIsAVersion() {
        assertEquals(Kind.VERSION, StorageClassifier.kindOf("versions/v1.json"))
    }

    @Test
    fun aVoiceNoteIsAudio() {
        assertEquals(Kind.AUDIO, StorageClassifier.kindOf("notes/n1.m4a"))
    }

    @Test
    fun aRecipeAndAnyLeftoverAreOther() {
        assertEquals(Kind.OTHER, StorageClassifier.kindOf("pages/p1/recipe.json"))
        assertEquals(Kind.OTHER, StorageClassifier.kindOf("pages/p1/original.jpg.abc.tmp"))
        assertEquals(Kind.OTHER, StorageClassifier.kindOf("something/else.bin"))
        assertEquals(Kind.OTHER, StorageClassifier.kindOf("pages/p1/nested/original.jpg"))
    }

    @Test
    fun theSeparatorsWindowsWritesAreReadTheSameWay() {
        assertEquals(Kind.CACHE, StorageClassifier.kindOf("pages\\p1\\render_x.webp"))
    }

    @Test
    fun anEmptyPathIsOther() {
        assertEquals(Kind.OTHER, StorageClassifier.kindOf(""))
        assertEquals(Kind.OTHER, StorageClassifier.kindOf("/"))
    }

    @Test
    fun eachKindAddsToItsOwnField() {
        val start = StorageBreakdown.Empty
        assertEquals(7L, StorageClassifier.add(start, Kind.ORIGINAL, 7).originalBytes)
        assertEquals(7L, StorageClassifier.add(start, Kind.CACHE, 7).cacheBytes)
        assertEquals(7L, StorageClassifier.add(start, Kind.TEXT, 7).textBytes)
        assertEquals(7L, StorageClassifier.add(start, Kind.VERSION, 7).versionBytes)
        assertEquals(7L, StorageClassifier.add(start, Kind.AUDIO, 7).audioBytes)
        assertEquals(7L, StorageClassifier.add(start, Kind.OTHER, 7).otherBytes)
    }

    @Test
    fun tallyAddsUpEveryFileInTheDocumentByKind() {
        write("pages/p1/original.jpg", 100)
        write("pages/p1/render_a.webp", 20)
        write("pages/p1/thumb.webp", 5)
        write("pages/p1/ocr.json", 9)
        write("versions/v1.json", 4)
        write("notes/n1.m4a", 3)
        write("pages/p1/recipe.json", 2)

        val tally = StorageClassifier.tally(root)

        assertEquals(100L, tally.originalBytes)
        assertEquals(25L, tally.cacheBytes)
        assertEquals(9L, tally.textBytes)
        assertEquals(4L, tally.versionBytes)
        assertEquals(3L, tally.audioBytes)
        assertEquals(2L, tally.otherBytes)
        assertEquals(143L, tally.totalBytes)
    }

    @Test
    fun aMissingFolderTakesNothing() {
        assertEquals(StorageBreakdown.Empty, StorageClassifier.tally(File(root, "gone")))
    }

    @Test
    fun bytesInCountsEveryFileUnderAFolder() {
        write("cache/a.pdf", 11)
        write("cache/nested/b.zip", 22)
        assertEquals(33L, StorageClassifier.bytesIn(root))
        assertEquals(0L, StorageClassifier.bytesIn(File(root, "absent")))
    }

    @Test
    fun onlyRenderFilesAreRenderCacheForTheClearAction() {
        write("pages/p1/render_a.webp", 1)
        write("pages/p1/thumb.webp", 1)
        assertEquals(true, StorageClassifier.isRenderCache(File(root, "pages/p1/render_a.webp")))
        assertEquals(false, StorageClassifier.isRenderCache(File(root, "pages/p1/thumb.webp")))
        assertEquals(false, StorageClassifier.isRenderCache(File(root, "pages/p1/render_missing.webp")))
    }

    @Test
    fun aPartialRenderIsCacheAndTheScratchFileOfARenderIsNeither() {
        write("pages/p1/partial-render_a.jpg", 1)
        write("pages/p1/render_b.jpg.1a2b3c4d.tmp", 1)
        assertEquals(StorageClassifier.Kind.CACHE, StorageClassifier.kindOf("pages/p1/partial-render_a.jpg"))
        assertEquals(StorageClassifier.Kind.OTHER, StorageClassifier.kindOf("pages/p1/render_b.jpg.1a2b3c4d.tmp"))
        assertEquals(true, StorageClassifier.isRenderCache(File(root, "pages/p1/partial-render_a.jpg")))
        assertEquals(false, StorageClassifier.isRenderCache(File(root, "pages/p1/render_b.jpg.1a2b3c4d.tmp")))
    }

    private fun write(path: String, bytes: Int) {
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes))
    }
}
