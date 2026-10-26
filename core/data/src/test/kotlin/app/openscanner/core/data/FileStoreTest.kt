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
    fun `clearing exports removes export folders too`() = runTest {
        val store = store()
        val folder = store.exportFile("doc_key", "d")
        File(folder, "page-1.jpg").apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
        val pdf = store.exportFile("doc_other", "pdf").apply { parentFile?.mkdirs() }
        pdf.writeBytes(byteArrayOf(2))

        store.clearExportCache()

        assertThat(folder.exists()).isFalse()
        assertThat(pdf.exists()).isFalse()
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
    fun `the recipe file round-trips as text`() = runTest {
        val store = store()
        val documentId = DocumentId("d6")
        val pageId = PageId("p6")

        store.writeRecipe(documentId, pageId, """{"recipeVersion":1}""")

        assertThat(store.readRecipe(documentId, pageId)).isEqualTo("""{"recipeVersion":1}""")
    }
}
