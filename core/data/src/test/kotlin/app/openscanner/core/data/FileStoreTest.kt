// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data

import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Every file write in the app goes through [FileStore], so the properties that keep a crash from
 * corrupting a document are worth testing directly (ARD 7.5, NFR-REL-002):
 *
 * - a write is atomic, so a reader never sees a half-written file;
 * - a leftover `*.tmp` from a killed process is swept, not treated as data;
 * - deleting a page removes its directory, not just its row.
 *
 * The temporary tree and the dispatchers come from `core:testing` (1.1-04); this class used to carry
 * its own copies of both.
 */
class FileStoreTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private fun store(): FileStore = temp.store

    @Test
    fun `writing bytes is atomic and returns the content hash`() = runTest {
        val store = store()
        val documentId = DocumentId("d1")
        val pageId = PageId("p1")
        val target = store.originalFile(documentId, pageId)

        val result = store.writeAtomically(target, byteArrayOf(1, 2, 3, 4))

        assertThat(result.isSuccess).isTrue()
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(1, 2, 3, 4))
        // No temporary file is left behind next to the committed one.
        assertThat(target.parentFile?.listFiles()?.map { it.name }).containsExactly("original.jpg")
        // The hash is the SHA-256 of the bytes actually written.
        assertThat(result.getOrNull()).hasLength(64)
    }

    @Test
    fun `a leftover temp file is swept and never read as data`() = runTest {
        val store = store()
        val documentId = DocumentId("d2")
        val pageId = PageId("p2")
        val target = store.originalFile(documentId, pageId)
        store.writeAtomically(target, byteArrayOf(9))
        val leftover = File(target.parentFile, "original.jpg.tmp")
        leftover.writeBytes(byteArrayOf(0))
        // Left by a run that died a while ago: the sweep spares only a scratch file a live write may still be using.
        leftover.setLastModified(System.currentTimeMillis() - 60L * 60 * 1000)

        val swept = store.sweepTempFiles()

        assertThat(swept).isEqualTo(1)
        assertThat(leftover.exists()).isFalse()
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(9))
    }

    @Test
    fun `a fresh temp file is a write in flight and is not swept`() = runTest {
        val store = store()
        val target = store.originalFile(DocumentId("d2b"), PageId("p2b"))
        store.writeAtomically(target, byteArrayOf(9))
        val inFlight = File(target.parentFile, "original.jpg.abcd1234.tmp")
        inFlight.writeBytes(byteArrayOf(0))

        assertThat(store.sweepTempFiles()).isEqualTo(0)
        assertThat(inFlight.exists()).isTrue()
    }

    @Test
    fun `a stream that fails part-way leaves no scratch file and keeps the old file`() = runTest {
        val store = store()
        val target = store.originalFile(DocumentId("d5"), PageId("p5"))
        store.writeAtomically(target, byteArrayOf(7))
        // The first chunk arrives, then the disk is full: the write fails, and its partial scratch file must go with it.
        val breaking = object : InputStream() {
            private var chunks = 0

            override fun read(): Int = throw IOException("No space left on device")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (chunks++ > 0) throw IOException("No space left on device")
                buffer.fill(1, offset, offset + length)
                return length
            }
        }

        val result = store.writeAtomically(target, breaking)

        assertThat(result.isSuccess).isFalse()
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(7))
        assertThat(target.parentFile?.listFiles()?.map { it.name }).containsExactly("original.jpg")
    }

    @Test
    fun `a leftover temp file in the share folder is swept too`() = runTest {
        val store = store()
        store.writeShared("share.pdf", byteArrayOf(1))
        val leftover = File(store.sharedFile("share.pdf").parentFile, "share.pdf.abcd1234.tmp")
        leftover.writeBytes(byteArrayOf(0))
        leftover.setLastModified(System.currentTimeMillis() - 60L * 60 * 1000)

        assertThat(store.sweepTempFiles()).isEqualTo(1)
        assertThat(leftover.exists()).isFalse()
        assertThat(store.sharedFile("share.pdf").readBytes()).isEqualTo(byteArrayOf(1))
    }

    @Test
    fun `a share copy older than a day is swept at startup and a fresh one is kept`() = runTest {
        val store = store()
        store.writeShared("old-invoice.csv", byteArrayOf(1))
        store.writeShared("fresh-invoice.csv", byteArrayOf(2))
        store.sharedFile("old-invoice.csv").setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)

        assertThat(store.sweepTempFiles()).isEqualTo(1)
        assertThat(store.sharedFile("old-invoice.csv").exists()).isFalse()
        assertThat(store.sharedFile("fresh-invoice.csv").readBytes()).isEqualTo(byteArrayOf(2))
    }

    @Test
    fun `clearing exports removes old export folders and reports the bytes freed`() = runTest {
        val store = store()
        val exportRoot = store.exportFile("probe", "pdf").parentFile!!
        val folder = File(exportRoot, "doc_key").apply { mkdirs() }
        val page = File(folder, "page-1.jpg").apply { writeBytes(byteArrayOf(1, 1, 1)) }
        val pdf = File(exportRoot, "doc_other.pdf").apply { writeBytes(byteArrayOf(2, 2)) }
        ageTree(exportRoot)

        val freed = store.clearExportCache()

        assertThat(folder.exists()).isFalse()
        assertThat(page.exists()).isFalse()
        assertThat(pdf.exists()).isFalse()
        assertThat(freed).isEqualTo(5L)
    }

    @Test
    fun `clearing exports keeps a live transfer, the files it shares and signature captures`() = runTest {
        val store = store()
        val exportRoot = store.exportFile("probe", "pdf").parentFile!!
        val session = File(exportRoot, "transfer/part-1.bin").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 1))
        }
        val shared = File(exportRoot, "transfer-share/share-1/report.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(2, 2, 2))
        }
        val signature = File(exportRoot, "signatures/capture.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(3))
        }
        val copy = File(exportRoot, "doc_key/page-1.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(4, 4, 4, 4))
        }
        ageTree(exportRoot)

        val freed = store.clearExportCache()

        assertThat(session.exists()).isTrue()
        assertThat(shared.exists()).isTrue()
        assertThat(signature.exists()).isTrue()
        assertThat(copy.exists()).isFalse()
        // Only the copy is freed: the live folders are counted as still present.
        assertThat(freed).isEqualTo(4L)
    }

    @Test
    fun `clearing exports spares an export written a moment ago`() = runTest {
        val store = store()
        val exportRoot = store.exportFile("probe", "pdf").parentFile!!
        val fresh = File(exportRoot, "doc_new.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(5))
        }

        val freed = store.clearExportCache()

        assertThat(fresh.exists()).isTrue()
        assertThat(freed).isEqualTo(0L)
    }

    // Every file and folder under the root is an hour old, so the grace period does not spare it.
    private fun ageTree(root: File) {
        val old = System.currentTimeMillis() - 60L * 60 * 1000
        root.walkBottomUp().forEach { it.setLastModified(old) }
    }

    @Test
    fun `rewriting the same path replaces the content`() = runTest {
        val store = store()
        val documentId = DocumentId("d3")
        val pageId = PageId("p3")
        val target = store.originalFile(documentId, pageId)

        store.writeAtomically(target, byteArrayOf(1))
        store.writeAtomically(target, byteArrayOf(2, 2))

        assertThat(target.readBytes()).isEqualTo(byteArrayOf(2, 2))
    }

    @Test
    fun `deleting a page removes its files`() = runTest {
        val store = store()
        val documentId = DocumentId("d4")
        val pageId = PageId("p4")
        store.writeAtomically(store.originalFile(documentId, pageId), byteArrayOf(1))
        store.writeAtomically(store.thumbFile(documentId, pageId), byteArrayOf(2))

        store.deletePage(documentId, pageId)

        assertThat(store.pageDir(documentId, pageId).exists()).isFalse()
        // The document directory itself survives, because other pages may live in it.
        assertThat(store.documentDir(documentId).exists()).isTrue()
    }

    /** A stream that counts its closes: it reads [CountingStream.SIZE] bytes, or every read fails when [failing]. */
    private class CountingStream(private val failing: Boolean = false) : InputStream() {
        var closes = 0
        private var left = SIZE

        override fun read(): Int = if (failing) throw IOException("No space left on device") else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (failing) throw IOException("No space left on device")
            if (left == 0) return -1
            val count = minOf(length, left)
            buffer.fill(1, offset, offset + count)
            left -= count
            return count
        }

        override fun close() {
            closes++
        }

        companion object {
            const val SIZE = 5
        }
    }

    @Test
    fun `a stream given to a write is closed whether the write works or fails`() = runTest {
        val store = store()
        val written = CountingStream()
        assertThat(store.writeAtomically(store.originalFile(DocumentId("d7"), PageId("p7")), written).isSuccess).isTrue()
        assertThat(written.closes).isEqualTo(1)

        val broken = CountingStream(failing = true)
        assertThat(store.writeAtomically(store.originalFile(DocumentId("d7"), PageId("p8")), broken).isSuccess).isFalse()
        assertThat(broken.closes).isEqualTo(1)
    }

    @Test
    fun `a render is named as the JPEG it holds`() {
        val render = store().renderFile(DocumentId("d9"), PageId("p9"), "key")

        assertThat(render.name).isEqualTo("render_key.jpg")
    }

    @Test
    fun `a pdf work copy left by a killed edit is swept`() = runTest {
        val store = store()
        val work = store.pdfWorkFile(DocumentId("d10"))
        work.parentFile?.mkdirs()
        work.writeBytes(byteArrayOf(0))
        work.setLastModified(System.currentTimeMillis() - 60L * 60 * 1000)

        assertThat(store.sweepTempFiles()).isEqualTo(1)
        assertThat(work.exists()).isFalse()
    }

    @Test
    fun `a render cache clears without touching originals`() = runTest {
        val store = store()
        val documentId = DocumentId("d5")
        val pageId = PageId("p5")
        val original = store.originalFile(documentId, pageId)
        store.writeAtomically(original, byteArrayOf(1))
        val render = store.renderFile(documentId, pageId, "abc")
        store.writeAtomically(render, byteArrayOf(2))
        store.writeAtomically(store.thumbFile(documentId, pageId), byteArrayOf(3))

        store.clearRenderCache(documentId)

        assertThat(original.exists()).isTrue()
        assertThat(render.exists()).isFalse()
        assertThat(store.thumbFile(documentId, pageId).exists()).isFalse()
    }

    @Test
    fun `pruning renders keeps a render still being written and removes the superseded partial`() = runTest {
        val store = store()
        val documentId = DocumentId("d11")
        val pageId = PageId("p11")
        val current = store.renderFile(documentId, pageId, "current")
        store.writeAtomically(current, byteArrayOf(1))
        val old = store.renderFile(documentId, pageId, "old")
        store.writeAtomically(old, byteArrayOf(2))
        // Another recipe's render is being written right now: its scratch file is named after its target and must survive the prune.
        val inFlight = File(current.parentFile, "render_next.jpg.abcd1234.tmp").apply { writeBytes(byteArrayOf(3)) }
        val partial = File(current.parentFile, "partial-render_old2.jpg").apply { writeBytes(byteArrayOf(4)) }

        store.pruneRenders(documentId, pageId, keep = current)

        assertThat(current.exists()).isTrue()
        assertThat(old.exists()).isFalse()
        assertThat(inFlight.exists()).isTrue()
        assertThat(partial.exists()).isFalse()
    }

    @Test
    fun `moving a pdf into place leaves the target whole and no source`() = runTest {
        val store = store()
        val documentId = DocumentId("d12")
        val source = File(store.documentDir(documentId), "original.pdf.work").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val target = store.pdfOriginal(documentId)

        val size = store.adoptPdf(source, target, keepSource = false).getOrThrow()

        assertThat(size).isEqualTo(3L)
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(source.exists()).isFalse()
    }

    @Test
    fun `the recipe file round-trips as text`() = runTest {
        val store = store()
        val documentId = DocumentId("d6")
        val pageId = PageId("p6")

        store.writeRecipe(documentId, pageId, """{"recipeVersion":1}""")

        assertThat(store.readRecipe(documentId, pageId)).isEqualTo("""{"recipeVersion":1}""")
    }
}
