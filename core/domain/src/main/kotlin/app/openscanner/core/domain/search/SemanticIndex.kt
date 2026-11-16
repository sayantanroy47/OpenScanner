// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.SemanticDao
import app.openscanner.core.database.TextChunkEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The semantic index: a page's text cut into chunks, and the vectors that let a question find a chunk by its meaning
 * (M6 6.4, FR-AI-014).
 *
 * **What is built and what is not.** Chunking, storage, the vector search and the fusion of its results with word search
 * are all real and used. What is missing is the embedder that turns a chunk into a vector: no model's weights are in the
 * repository or in the pack catalogue (docs/models.md has no embedding row), and a vector made by anything else would be a
 * fake. Until a model is delivered, chunks are stored with no vector, the vector search finds nothing, and the answers come
 * from word search alone. [storeEmbedding] is the one write path a model will use; the tests use it with hand-made vectors
 * to prove the search end to end.
 *
 * Vectors are read for one model at a time ([model]), so an old model's vectors are never mixed into a new model's search.
 *
 * @param model the id of the embedding model the vectors come from.
 * @param dimension the length of that model's vectors.
 */
class SemanticIndex(
    private val dao: SemanticDao,
    private val dispatchers: AppDispatchers,
    private val model: String = EMBEDDING_MODEL_ID,
    private val dimension: Int = EMBEDDING_DIMENSION,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /**
     * False when the organisation's managed configuration turns on-device AI off (`disable_ai`, A11d-026): nothing is indexed and
     * the vector search finds nothing, as the "Managed by your organisation" section says.
     */
    private val aiAllowed: () -> Boolean = { true },
) {
    private val lock = Mutex()

    /** The matrix as last built, or null when it must be built again before the next search. Guarded by [lock]. */
    private var built: VectorIndex? = null

    /** How many embedded chunks the matrix was built from, so a change made elsewhere is noticed. Guarded by [lock]. */
    private var builtFrom: Int = -1

    /**
     * Cuts a page's text into chunks and stores them in place of the page's old chunks.
     *
     * A page that is indexed again loses its old vectors with its old chunks, because the text they were made from is
     * gone. Returns the number of chunks written; a blank page writes none.
     */
    suspend fun indexPage(pageId: String, documentId: String, text: String): Int = withContext(dispatchers.io) {
        if (!aiAllowed()) return@withContext 0
        val stamp = now()
        val chunks = TextChunker.chunk(text).mapIndexed { position, body ->
            TextChunkEntity(
                pageId = pageId,
                documentId = documentId,
                chunkIndex = position,
                text = body,
                updatedAt = stamp,
            )
        }
        dao.replaceChunks(pageId, chunks)
        lock.withLock { built = null }
        chunks.size
    }

    /**
     * Stores the vector of one chunk, made by the model named in [model].
     *
     * @return false, and stores nothing, when the vector does not have [dimension] values.
     */
    suspend fun storeEmbedding(chunkId: Long, vector: FloatArray): Boolean = withContext(dispatchers.io) {
        if (vector.size != dimension || !vector.all { it.isFinite() }) return@withContext false
        dao.setEmbedding(chunkId, VectorMath.encode(VectorMath.normalized(vector)), dimension, model)
        lock.withLock { built = null }
        true
    }

    /**
     * The [k] chunks whose vectors are closest to [query], best first. Empty when no chunk has a vector from [model].
     *
     * @throws IllegalArgumentException when [query] does not have [dimension] values. A query of the wrong length is a
     *   caller's bug, and an empty result would hide it.
     */
    suspend fun topK(query: FloatArray, k: Int, accept: (documentId: String) -> Boolean = { true }): List<VectorHit> =
        withContext(dispatchers.io) {
            require(query.size == dimension) { "query has ${query.size} values, the index holds $dimension" }
            if (!aiAllowed()) return@withContext emptyList()
            lock.withLock {
                val embedded = dao.embeddedCount(model)
                val current = built
                val index = if (current != null && builtFrom == embedded) {
                    current
                } else {
                    build(embedded).also {
                        built = it
                        builtFrom = embedded
                    }
                }
                index.topK(query, k, accept)
            }
        }

    /** Reads every embedded chunk of [model] into a fresh matrix, in batches so the rows never sit in memory twice. */
    private suspend fun build(expected: Int): VectorIndex {
        val index = VectorIndex(dimension, expected)
        var cursor = 0L
        while (true) {
            val batch = dao.embeddedAfter(model, cursor, BATCH)
            if (batch.isEmpty()) break
            for (row in batch) {
                val vector = VectorMath.decode(row.embedding)
                if (vector != null && vector.size == dimension) index.add(row.id, row.pageId, vector, row.documentId)
            }
            cursor = batch.last().id
        }
        return index
    }

    companion object {
        /** The embedding model the vectors are expected from. Its weights are not shipped yet (docs/models.md). */
        const val EMBEDDING_MODEL_ID: String = "multilingual-e5-small"

        /** The length of that model's vectors (384 for multilingual-e5-small). */
        const val EMBEDDING_DIMENSION: Int = 384

        /** Rows read per batch while the matrix is built. */
        const val BATCH: Int = 1000
    }
}
