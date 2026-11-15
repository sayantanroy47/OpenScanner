// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.ChunkRow
import app.openscanner.core.database.DocumentTextRow
import app.openscanner.core.database.EmbeddedChunkRow
import app.openscanner.core.database.PagePositionRow
import app.openscanner.core.database.PageTextRow
import app.openscanner.core.database.SavedSearchEntity
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.SemanticDao
import app.openscanner.core.database.TextChunkEntity
import app.openscanner.core.database.UnindexedRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * An in-memory [SemanticDao] for tests of the semantic index and the search above it. Nothing here ships: the real DAO is
 * exercised by the device lane.
 *
 * [pageText] is what the word index holds for each page, as document id and text, and [pagePositionRows] is the page
 * table's row for it. [addPage] writes both, the way the app's writers do.
 */
class FakeSemanticDao : SemanticDao {
    val chunkRows = mutableListOf<TextChunkEntity>()
    val pageText = linkedMapOf<String, Pair<String, String>>()
    val pagePositionRows = mutableListOf<PagePositionRow>()
    val savedRows = mutableListOf<SavedSearchEntity>()
    private val savedFlow = MutableStateFlow<List<SavedSearchEntity>>(emptyList())
    private var nextId = 1L

    /** Records a page as indexed and placed in its document. */
    fun addPage(pageId: String, documentId: String, text: String, pageIndex: Int = 0) {
        pageText[pageId] = documentId to text
        pagePositionRows += PagePositionRow(pageId, documentId, pageIndex)
    }

    override suspend fun insertChunks(chunks: List<TextChunkEntity>) {
        chunks.forEach { chunkRows += it.copy(id = nextId++) }
    }

    override suspend fun deleteChunksForPage(pageId: String) {
        chunkRows.removeAll { it.pageId == pageId }
    }

    override suspend fun chunksOfPage(pageId: String): List<ChunkRow> = chunkRows
        .filter { it.pageId == pageId }
        .sortedBy { it.chunkIndex }
        .map { ChunkRow(it.id, it.pageId, it.documentId, it.chunkIndex, it.text) }

    override suspend fun chunkCount(): Int = chunkRows.size

    override suspend fun embeddedCount(model: String): Int =
        chunkRows.count { it.embedding != null && it.model == model }

    override suspend fun embeddedAfter(model: String, afterId: Long, limit: Int): List<EmbeddedChunkRow> = chunkRows
        .filter { it.embedding != null && it.model == model && it.id > afterId }
        .sortedBy { it.id }
        .take(limit)
        .map { EmbeddedChunkRow(it.id, it.pageId, it.documentId, it.text, it.embedding!!) }

    override suspend fun setEmbedding(id: Long, embedding: ByteArray, dim: Int, model: String) {
        val at = chunkRows.indexOfFirst { it.id == id }
        if (at >= 0) chunkRows[at] = chunkRows[at].copy(embedding = embedding, dim = dim, model = model)
    }

    override suspend fun textOfPages(pageIds: List<String>): List<PageTextRow> =
        pageIds.mapNotNull { id -> pageText[id]?.let { PageTextRow(id, it.second) } }

    override suspend fun textOfDocuments(documentIds: List<String>): List<DocumentTextRow> = pageText.values
        .filter { it.first in documentIds }
        .map { DocumentTextRow(it.first, it.second) }

    override suspend fun pagePositions(pageIds: List<String>): List<PagePositionRow> =
        pagePositionRows.filter { it.pageId in pageIds }

    override fun observeSavedSearches(): Flow<List<SavedSearchEntity>> = savedFlow

    override suspend fun saveSearch(search: SavedSearchEntity) {
        savedRows.removeAll { it.id == search.id }
        savedRows += search
        savedFlow.value = savedRows.toList()
    }

    override suspend fun renameSavedSearch(id: String, name: String, updatedAt: Long) {
        val at = savedRows.indexOfFirst { it.id == id }
        if (at >= 0) savedRows[at] = savedRows[at].copy(name = name, updatedAt = updatedAt)
        savedFlow.value = savedRows.toList()
    }

    override suspend fun deleteSavedSearch(id: String) {
        savedRows.removeAll { it.id == id }
        savedFlow.value = savedRows.toList()
    }
}

/**
 * An in-memory [SearchDao] that ranks by plain containment, so the search provider can run in a host test. The device lane
 * tests the real `bm25` ranking; this one only has to find the words.
 *
 * [failing] makes every word query throw, for the path where the index is broken.
 */
class MatchingSearchDao : SearchDao {
    val rows = mutableListOf<IndexedPage>()
    var failing: Boolean = false

    data class IndexedPage(val pageId: String, val documentId: String, val title: String, val text: String)

    override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) {
        rows += IndexedPage(pageId, documentId, title, text)
    }

    override suspend fun searchWords(match: String, limit: Int, filtered: Boolean, docIds: List<String>): List<SearchHitRow> {
        if (failing) error("the index is broken")
        val terms = match.split(' ').map { it.trim('"', '*').lowercase() }.filter { it.isNotEmpty() }
        return rows
            .filter { row -> !filtered || row.documentId in docIds }
            .filter { row -> terms.all { term -> (row.title + " " + row.text).lowercase().contains(term) } }
            .take(limit)
            .map { row ->
                SearchHitRow(
                    pageId = row.pageId,
                    documentId = row.documentId,
                    title = row.title,
                    snippet = row.text.take(SNIPPET),
                    score = 1.0,
                    titleMatched = terms.isNotEmpty() && row.title.lowercase().contains(terms.first()),
                    updatedAt = 0L,
                )
            }
    }

    override suspend fun searchSubstring(
        match: String,
        needle: String,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
    ): List<ScanHitRow> = emptyList()

    override suspend fun scanShort(query: String, scanned: Int, limit: Int, filtered: Boolean, docIds: List<String>): List<ScanHitRow> =
        emptyList()

    override suspend fun searchSubstringSpelled(
        match: String,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
        v1: String,
        v2: String,
        v3: String,
        v4: String,
    ): List<ScanHitRow> = searchSubstring(match, v1, limit, filtered, docIds)

    override suspend fun scanShortSpelled(
        v1: String,
        v2: String,
        v3: String,
        v4: String,
        scanned: Int,
        limit: Int,
        filtered: Boolean,
        docIds: List<String>,
    ): List<ScanHitRow> = scanShort(v1, scanned, limit, filtered, docIds)

    override suspend fun retitle(documentId: String, title: String) = Unit

    override suspend fun unindexPage(pageId: String) {
        rows.removeAll { it.pageId == pageId }
    }

    override suspend fun unindexDocument(documentId: String) {
        rows.removeAll { it.documentId == documentId }
    }

    override suspend fun indexedPageCount(): Int = rows.size

    override suspend fun indexedDocumentCount(): Int = rows.map { it.documentId }.toSet().size

    override suspend fun clear() {
        rows.clear()
    }

    override suspend fun indexedTextOf(pageId: String): String? = rows.firstOrNull { it.pageId == pageId }?.text

    override suspend fun hasPage(pageId: String): Int = rows.count { it.pageId == pageId }

    override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = emptyList()

    override suspend fun rebuildWords() = Unit

    override suspend fun rebuildSubstrings() = Unit

    private companion object {
        const val SNIPPET = 60
    }
}
