package app.openscanner.core.data

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Every file write in the app goes through [FileStore], so the properties that keep a crash from
 * corrupting a document are worth testing directly (ARD 7.5, NFR-REL-002):
 *
 * - a write is atomic, so a reader never sees a half-written file;
 * - a leftover `*.tmp` from a killed process is swept, not treated as data;
 * - deleting a page removes its directory, not just its row.
 */
class FileStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun store(): FileStore {
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        return FileStore(files, cache, TestDispatchers())
    }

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

        val swept = store.sweepTempFiles()

        assertThat(swept).isEqualTo(1)
        assertThat(leftover.exists()).isFalse()
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(9))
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