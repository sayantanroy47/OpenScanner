// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SemanticIndex
import app.openscanner.core.domain.search.SmartFolder
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSemanticDao
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The smart folders as the search screen holds them (M6 6.4, FR-LIB-010): a question is saved under its own words, counted
 * against the library as it is, read again when the library changes, and removed without touching what it found.
 */
class SmartViewsViewModelTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun installMainDispatcher() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private class ImmediateDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    /** Word hits that can be changed while the screen is open, so a library change is something the tests can make. */
    private class LiveWords : SearchDao {
        val hits = mutableListOf<SearchHitRow>()
        var failing = false

        override suspend fun searchWords(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<SearchHitRow> {
            if (failing) error("the index is broken")
            return hits.toList()
        }

        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) =
            Unit

        override suspend fun retitle(documentId: String, title: String) = Unit
        override suspend fun unindexPage(pageId: String) = Unit
        override suspend fun unindexDocument(documentId: String) = Unit
        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()

        // The spelled queries behind SearchDao's two defaults (R14c-001); this fake answers the defaults itself.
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

        override suspend fun scanShort(
            query: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()

        override suspend fun indexedPageCount(): Int = 1
        override suspend fun indexedDocumentCount(): Int = 1
        override suspend fun clear() = Unit
        override suspend fun indexedTextOf(pageId: String): String? = null
        override suspend fun hasPage(pageId: String): Int = 0
        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = emptyList()
        override suspend fun rebuildWords() = Unit
        override suspend fun rebuildSubstrings() = Unit
    }

    /**
     * The queries in this file are "total", not "invoice": since 6.4 the parser reads "invoice" as a receipt-type filter, which
     * leaves no words for the word index, so those queries would never reach these hits.
     */
    private fun hit(pageId: String, documentId: String) = SearchHitRow(
        pageId = pageId,
        documentId = documentId,
        title = "Invoice $documentId",
        snippet = "a \u0001total\u0002 for March",
        score = -1.0,
        titleMatched = false,
        updatedAt = 0L,
    )

    private fun liveDocument(id: String) = DocumentEntity(
        id = id,
        kind = "SCAN",
        title = "Doc $id",
        docType = "receipt",
        typeConfidence = null,
        pageCount = 1,
        sizeBytes = 1L,
        pinned = false,
        color = null,
        sourceMode = "document",
        processingState = "IDLE",
        createdAt = 0L,
        updatedAt = 0L,
        trashedAt = null,
        isDraft = false,
    )

    private class Harness(
        val viewModel: SearchViewModel,
        val saved: MutableList<Pair<String, String>>,
        val removed: MutableList<String>,
        val folders: MutableStateFlow<List<SmartFolder>>,
        val libraryChanges: MutableSharedFlow<Unit>,
        val words: LiveWords,
    )

    private fun harness(
        initialHits: List<SearchHitRow> = listOf(hit("p1", "d1"), hit("p2", "d2")),
        folders: List<SmartFolder> = emptyList(),
        failSaves: Boolean = false,
    ): Harness {
        val words = LiveWords().also { it.hits += initialHits }
        val store = FakeDocumentStore()
        runBlocking { listOf("d1", "d2", "d3").forEach { store.documents.insert(liveDocument(it)) } }
        val semanticDao = FakeSemanticDao()
        val provider = SearchProvider(words, ImmediateDispatchers())
        val natural = NaturalSearch(
            words = provider,
            semantic = SemanticIndex(semanticDao, ImmediateDispatchers(), dimension = 3),
            semanticDao = semanticDao,
            documents = store.documents,
            pages = store.pages,
            dispatchers = ImmediateDispatchers(),
        )
        val saved = mutableListOf<Pair<String, String>>()
        val removed = mutableListOf<String>()
        val folderFlow = MutableStateFlow(folders)
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val viewModel = SearchViewModel(
            searchProvider = provider,
            search = natural,
            smartFolders = folderFlow,
            libraryChanges = changes,
            onSaveFolder = { name, query ->
                saved += name to query
                if (failSaves) {
                    OsResult.failure(OsError.Failed("error_smart_folder_invalid"))
                } else {
                    OsResult.success(SmartFolder("f${saved.size}", name, query, 0L))
                }
            },
            onRemoveFolder = { id ->
                removed += id
                OsResult.success(Unit)
            },
            onDelete = { OsResult.success(Unit) },
            onRestore = { OsResult.success(Unit) },
            onOpen = { _, _, _ -> },
        )
        return Harness(viewModel, saved, removed, folderFlow, changes, words)
    }

    /** Types a question and lets the debounce and the search run, as a person's pause does. */
    private fun TestScope.typeAndWait(harness: Harness, query: String) {
        harness.viewModel.onAction(SearchAction.SetQuery(query))
        advanceTimeBy(SearchViewModel.DEBOUNCE_MS + 1)
        advanceUntilIdle()
    }

    @Test
    fun `saving a question names the folder by the question and leaves the screen showing it as saved`() = runTest {
        val harness = harness()
        typeAndWait(harness, "total")

        harness.viewModel.onAction(SearchAction.SaveFolder)
        advanceUntilIdle()

        assertThat(harness.saved).containsExactly("total" to "total")
        val state = harness.viewModel.uiState.value
        assertThat(state.isSavedQuery).isTrue()
        assertThat(state.canSave).isFalse()
    }

    @Test
    fun `a question that is not saved can be saved, and a blank one cannot`() = runTest {
        val harness = harness()
        typeAndWait(harness, "total")

        assertThat(harness.viewModel.uiState.value.canSave).isTrue()

        harness.viewModel.onAction(SearchAction.SetQuery("   "))
        advanceUntilIdle()
        harness.viewModel.onAction(SearchAction.SaveFolder)
        advanceUntilIdle()

        assertThat(harness.saved).isEmpty()
    }

    @Test
    fun `a refused save reports why and does not show the folder as saved`() = runTest {
        val harness = harness(failSaves = true)
        typeAndWait(harness, "total")

        harness.viewModel.onAction(SearchAction.SaveFolder)
        advanceUntilIdle()

        val state = harness.viewModel.uiState.value
        assertThat(state.isSavedQuery).isFalse()
        assertThat(state.messageKey).isEqualTo("error_smart_folder_invalid")
    }

    @Test
    fun `each folder shows the number of documents its question finds now`() = runTest {
        val harness = harness(
            folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)),
        )
        advanceUntilIdle()

        val row = harness.viewModel.uiState.value.smartFolders.single()
        assertThat(row.folder.name).isEqualTo("Invoices")
        assertThat(row.count).isEqualTo(2)
    }

    @Test
    fun `a folder count moves when the library does, without the screen being asked`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.smartFolders.single().count).isEqualTo(2)

        harness.words.hits += hit("p3", "d3")
        harness.libraryChanges.tryEmit(Unit)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.smartFolders.single().count).isEqualTo(3)
    }

    @Test
    fun `a folder whose question fails shows no count, not a count of zero`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        harness.words.failing = true
        harness.libraryChanges.tryEmit(Unit)
        advanceUntilIdle()

        val row = harness.viewModel.uiState.value.smartFolders.single()
        assertThat(row.count).isNull()
    }

    @Test
    fun `a folder that is saved later appears in the list`() = runTest {
        val harness = harness()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.smartFolders).isEmpty()

        harness.folders.value = listOf(SmartFolder("f9", "Receipts", "receipts", 0L))
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.smartFolders.map { it.folder.name }).containsExactly("Receipts")
    }

    @Test
    fun `opening a folder shows its question and its results, and marks the folder as open`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()

        val state = harness.viewModel.uiState.value
        assertThat(state.query).isEqualTo("total")
        assertThat(state.openSmartFolderId).isEqualTo("f1")
        assertThat(state.results.map { it.pageId }).containsExactly("p1", "p2").inOrder()
    }

    @Test
    fun `an open folder's results are read again when the library changes`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()
        harness.viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.results).hasSize(2)

        harness.words.hits += hit("p3", "d3")
        harness.libraryChanges.tryEmit(Unit)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.results).hasSize(3)
    }

    @Test
    fun `typing a new question leaves the open folder`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()
        harness.viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.SetQuery("receipt"))

        assertThat(harness.viewModel.uiState.value.openSmartFolderId).isNull()
    }

    @Test
    fun `removing the open folder calls the remover, keeps the results, and clears the saved mark`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()
        harness.viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.RemoveFolder)
        advanceUntilIdle()

        assertThat(harness.removed).containsExactly("f1")
        val state = harness.viewModel.uiState.value
        assertThat(state.openSmartFolderId).isNull()
        assertThat(state.results).hasSize(2)
    }

    @Test
    fun `removing with no folder open does nothing`() = runTest {
        val harness = harness()
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.RemoveFolder)
        advanceUntilIdle()

        assertThat(harness.removed).isEmpty()
    }

    @Test
    fun `opening a folder id that is not in the list does nothing`() = runTest {
        val harness = harness()
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.OpenFolder("missing"))
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.query).isEmpty()
        assertThat(harness.viewModel.uiState.value.openSmartFolderId).isNull()
    }

    @Test
    fun `clearing the field closes the open folder and keeps the folder list`() = runTest {
        val harness = harness(folders = listOf(SmartFolder("f1", "Invoices", "total", 0L)))
        advanceUntilIdle()
        harness.viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()

        harness.viewModel.onAction(SearchAction.Clear)

        val state = harness.viewModel.uiState.value
        assertThat(state.openSmartFolderId).isNull()
        assertThat(state.smartFolders.map { it.folder.id }).containsExactly("f1")
    }

    @Test
    fun `a question with filters reports the filters it found, and keeps the hits that meet them`() = runTest {
        // Every live fixture document is a receipt, so "receipts" keeps the word hits and the kind filter drops nothing.
        val harness = harness()
        typeAndWait(harness, "total receipts")

        val state = harness.viewModel.uiState.value
        assertThat(state.parsed!!.filters).hasSize(1)
        assertThat(state.parsed!!.text).isEqualTo("total")
        assertThat(state.results.map { it.pageId }).containsExactly("p1", "p2").inOrder()
    }

    @Test
    fun `a type word no hit meets is read again as plain words, so the words still find their documents`() = runTest {
        // "passports" is the passport type, which no fixture document has; read as a word, it finds the pages that hold "total".
        val harness = harness()
        typeAndWait(harness, "total passports")

        val state = harness.viewModel.uiState.value
        assertThat(state.results.map { it.pageId }).containsExactly("p1", "p2").inOrder()
        assertThat(state.isEmptyResult).isFalse()
    }

    @Test
    fun `a question with no filters reports no filters`() = runTest {
        val harness = harness()
        typeAndWait(harness, "total")

        assertThat(harness.viewModel.uiState.value.parsed!!.hasFilters).isFalse()
    }
}
