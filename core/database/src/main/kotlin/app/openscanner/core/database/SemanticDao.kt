// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * The semantic half of search (M6 6.4): chunks and their vectors, the page-text lookups an answer needs, and smart
 * folders.
 *
 * Kept apart from [SearchDao] on purpose. That DAO is the word index's contract and is implemented by test fakes in
 * other modules; growing it would ripple into every one of them for a feature they do not use.
 */
@Dao
interface SemanticDao {
    @Insert
    suspend fun insertChunks(chunks: List<TextChunkEntity>)

    @Query("DELETE FROM text_chunk WHERE pageId = :pageId")
    suspend fun deleteChunksForPage(pageId: String)

    /**
     * Replaces a page's chunks in one transaction, so a re-indexed page never has a half-old set of chunks.
     * Embeddings are dropped with the old chunks: a changed text has new chunks, which need new vectors.
     */
    @Transaction
    suspend fun replaceChunks(pageId: String, chunks: List<TextChunkEntity>) {
        deleteChunksForPage(pageId)
        if (chunks.isNotEmpty()) insertChunks(chunks)
    }

    @Query("SELECT id, pageId, documentId, chunkIndex, text FROM text_chunk WHERE pageId = :pageId ORDER BY chunkIndex")
    suspend fun chunksOfPage(pageId: String): List<ChunkRow>

    @Query("SELECT COUNT(*) FROM text_chunk")
    suspend fun chunkCount(): Int

    @Query("SELECT COUNT(*) FROM text_chunk WHERE embedding IS NOT NULL AND model = :model")
    suspend fun embeddedCount(model: String): Int

    /**
     * The next embedded chunks for [model] after [afterId], in id order. The vector index reads the whole matrix in these
     * batches, so the cursor keeps one batch's memory bounded however large the library is.
     */
    @Query(
        """
        SELECT id, pageId, documentId, text, embedding FROM text_chunk
        WHERE embedding IS NOT NULL AND model = :model AND id > :afterId
        ORDER BY id LIMIT :limit
        """,
    )
    suspend fun embeddedAfter(model: String, afterId: Long, limit: Int): List<EmbeddedChunkRow>

    /** Writes one chunk's vector. This is the only writer of [TextChunkEntity.embedding]. */
    @Query("UPDATE text_chunk SET embedding = :embedding, dim = :dim, model = :model WHERE id = :id")
    suspend fun setEmbedding(id: Long, embedding: ByteArray, dim: Int, model: String)

    /** The indexed text of the given pages, which an answer cites. */
    @Query("SELECT pageId, text FROM page_text WHERE pageId IN (:pageIds)")
    suspend fun textOfPages(pageIds: List<String>): List<PageTextRow>

    /** The indexed text of every page of the given documents, for the amount filter. */
    @Query("SELECT documentId, text FROM page_text WHERE documentId IN (:documentIds)")
    suspend fun textOfDocuments(documentIds: List<String>): List<DocumentTextRow>

    /** Page positions for a result's citation: the page's place in its document, not its id. */
    @Query("SELECT id AS pageId, documentId, pageIndex FROM page WHERE id IN (:pageIds)")
    suspend fun pagePositions(pageIds: List<String>): List<PagePositionRow>

    @Query("SELECT * FROM saved_search ORDER BY createdAt ASC")
    fun observeSavedSearches(): Flow<List<SavedSearchEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSearch(search: SavedSearchEntity)

    @Query("UPDATE saved_search SET name = :name, updatedAt = :updatedAt WHERE id = :id")
    suspend fun renameSavedSearch(id: String, name: String, updatedAt: Long)

    @Query("DELETE FROM saved_search WHERE id = :id")
    suspend fun deleteSavedSearch(id: String)
}

/** A chunk without its vector, for showing and for tests. */
class ChunkRow(
    val id: Long,
    val pageId: String,
    val documentId: String,
    val chunkIndex: Int,
    val text: String,
)

/** A chunk that has a vector, with the vector as stored. */
class EmbeddedChunkRow(
    val id: Long,
    val pageId: String,
    val documentId: String,
    val text: String,
    val embedding: ByteArray,
)

class PageTextRow(
    val pageId: String,
    val text: String,
)

class DocumentTextRow(
    val documentId: String,
    val text: String,
)

class PagePositionRow(
    val pageId: String,
    val documentId: String,
    val pageIndex: Int,
)
