// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.testing.FakeSemanticDao
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SemanticIndexTest {
    private val dao = FakeSemanticDao()

    private fun index(dimension: Int = 3) = SemanticIndex(
        dao = dao,
        dispatchers = TestDispatchers(eager = true),
        dimension = dimension,
        now = { 42L },
    )

    @Test
    fun `indexing a page stores its text as chunks in reading order, with the page and document`() = runTest {
        val written = index().indexPage("p1", "d1", "First sentence. Second sentence.")

        assertThat(written).isEqualTo(1)
        val chunk = dao.chunksOfPage("p1").single()
        assertThat(chunk.text).isEqualTo("First sentence. Second sentence.")
        assertThat(chunk.documentId).isEqualTo("d1")
        assertThat(chunk.chunkIndex).isEqualTo(0)
    }

    @Test
    fun `with on-device AI turned off by the organisation, nothing is indexed and nothing is found`() = runTest {
        // A11d-026: the managed disable_ai setting must stop semantic search, as the managed section says it does.
        val off = SemanticIndex(dao = dao, dispatchers = TestDispatchers(eager = true), dimension = 3, aiAllowed = { false })

        assertThat(off.indexPage("p1", "d1", "First sentence. Second sentence.")).isEqualTo(0)
        assertThat(dao.chunksOfPage("p1")).isEmpty()
        assertThat(off.topK(floatArrayOf(1f, 0f, 0f), k = 5)).isEmpty()
    }

    @Test
    fun `a long page is stored as several chunks, numbered from zero`() = runTest {
        val text = (1..60).joinToString(" ") { "Sentence number $it is here, with some filler words to make it longer." }

        val written = index().indexPage("p1", "d1", text)

        assertThat(written).isGreaterThan(1)
        assertThat(dao.chunksOfPage("p1").map { it.chunkIndex }).isEqualTo((0 until written).toList())
    }

    @Test
    fun `a blank page stores no chunks`() = runTest {
        assertThat(index().indexPage("p1", "d1", "   \n ")).isEqualTo(0)
        assertThat(dao.chunkCount()).isEqualTo(0)
    }

    @Test
    fun `indexing a page again replaces its chunks rather than adding to them`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "Old text here.")

        semantic.indexPage("p1", "d1", "New text here.")

        assertThat(dao.chunksOfPage("p1").map { it.text }).containsExactly("New text here.")
    }

    @Test
    fun `chunks of other pages are not touched by indexing one page`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "Keep me.")

        semantic.indexPage("p2", "d1", "Other page.")

        assertThat(dao.chunksOfPage("p1").map { it.text }).containsExactly("Keep me.")
    }

    @Test
    fun `with no vectors the search finds nothing, and no model is needed for that`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "Some text.")

        assertThat(semantic.topK(floatArrayOf(1f, 0f, 0f), 5)).isEmpty()
    }

    @Test
    fun `a stored vector is found by a similar query and reports its page`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "A sofa from the shop.")
        semantic.indexPage("p2", "d1", "A receipt for lamps.")
        val sofa = dao.chunksOfPage("p1").single().id
        val lamp = dao.chunksOfPage("p2").single().id
        semantic.storeEmbedding(sofa, floatArrayOf(1f, 0f, 0f))
        semantic.storeEmbedding(lamp, floatArrayOf(0f, 1f, 0f))

        val hits = semantic.topK(floatArrayOf(0.9f, 0.1f, 0f), 1)

        assertThat(hits.single().chunkId).isEqualTo(sofa)
        assertThat(hits.single().pageId).isEqualTo("p1")
    }

    @Test
    fun `storing a vector of the wrong length stores nothing and says so`() = runTest {
        val semantic = index(dimension = 3)
        semantic.indexPage("p1", "d1", "Text.")
        val chunk = dao.chunksOfPage("p1").single().id

        assertThat(semantic.storeEmbedding(chunk, floatArrayOf(1f, 0f))).isFalse()
        assertThat(dao.embeddedCount(SemanticIndex.EMBEDDING_MODEL_ID)).isEqualTo(0)
    }

    @Test
    fun `storing a vector with a value that is not a number stores nothing`() = runTest {
        val semantic = index(dimension = 3)
        semantic.indexPage("p1", "d1", "Text.")
        val chunk = dao.chunksOfPage("p1").single().id

        assertThat(semantic.storeEmbedding(chunk, floatArrayOf(1f, Float.NaN, 0f))).isFalse()
        assertThat(dao.embeddedCount(SemanticIndex.EMBEDDING_MODEL_ID)).isEqualTo(0)
    }

    @Test
    fun `a query of the wrong length is an error, not an empty result`() = runTest {
        val thrown = runCatching { index(dimension = 3).topK(floatArrayOf(1f), 5) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `re-indexing a page drops its vectors, because they were made from text that is gone`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "Before.")
        semantic.storeEmbedding(dao.chunksOfPage("p1").single().id, floatArrayOf(1f, 0f, 0f))
        assertThat(semantic.topK(floatArrayOf(1f, 0f, 0f), 5)).hasSize(1)

        semantic.indexPage("p1", "d1", "After.")

        assertThat(semantic.topK(floatArrayOf(1f, 0f, 0f), 5)).isEmpty()
    }

    @Test
    fun `a vector stored after a search is found by the next search`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "One.")
        semantic.indexPage("p2", "d1", "Two.")
        val first = dao.chunksOfPage("p1").single().id
        semantic.storeEmbedding(first, floatArrayOf(1f, 0f, 0f))
        assertThat(semantic.topK(floatArrayOf(0f, 1f, 0f), 5).map { it.chunkId }).containsExactly(first)

        val second = dao.chunksOfPage("p2").single().id
        semantic.storeEmbedding(second, floatArrayOf(0f, 1f, 0f))

        assertThat(semantic.topK(floatArrayOf(0f, 1f, 0f), 1).single().chunkId).isEqualTo(second)
    }

    @Test
    fun `a vector written by another model is never mixed into this model's search`() = runTest {
        val semantic = index()
        semantic.indexPage("p1", "d1", "Text.")
        val chunk = dao.chunksOfPage("p1").single().id
        dao.setEmbedding(chunk, VectorMath.encode(floatArrayOf(1f, 0f, 0f)), 3, "some-other-model")

        assertThat(semantic.topK(floatArrayOf(1f, 0f, 0f), 5)).isEmpty()
    }

    @Test
    fun `a stored vector of the wrong length is skipped when the index is built`() = runTest {
        val semantic = index(dimension = 3)
        semantic.indexPage("p1", "d1", "Good.")
        semantic.indexPage("p2", "d1", "Bad.")
        val good = dao.chunksOfPage("p1").single().id
        val bad = dao.chunksOfPage("p2").single().id
        semantic.storeEmbedding(good, floatArrayOf(1f, 0f, 0f))
        dao.setEmbedding(bad, VectorMath.encode(floatArrayOf(1f, 0f)), 2, SemanticIndex.EMBEDDING_MODEL_ID)

        assertThat(semantic.topK(floatArrayOf(1f, 0f, 0f), 5).map { it.chunkId }).containsExactly(good)
    }

    @Test
    fun `the index is read in batches, so every vector is found across batch boundaries`() = runTest {
        val semantic = index(dimension = 2)
        val count = SemanticIndex.BATCH + 37
        for (n in 0 until count) {
            semantic.indexPage("p$n", "d1", "Text $n.")
        }
        for (n in 0 until count) {
            val chunk = dao.chunksOfPage("p$n").single().id
            semantic.storeEmbedding(chunk, floatArrayOf(1f, n.toFloat()))
        }

        val hits = semantic.topK(floatArrayOf(1f, 0f), count)

        assertThat(hits).hasSize(count)
    }

    @Test
    fun `the default model and dimension are the ones the architecture names`() {
        assertThat(SemanticIndex.EMBEDDING_MODEL_ID).isEqualTo("multilingual-e5-small")
        assertThat(SemanticIndex.EMBEDDING_DIMENSION).isEqualTo(384)
    }
}
