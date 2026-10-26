// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.trashOver
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * FR-LIB-005: **a document can be renamed, and the details sheet shows what it is.**
 *
 * The rename path is short — a text field, `DocumentAction.Rename`, `DocumentActions.rename`,
 * `DocumentRepository.rename`, one `UPDATE` — and every link in it was written before this test
 * existed, which is exactly why it is worth one. The failure this catches is the "wired but not
 * connected" kind that DEFERRALS §8 is a catalogue of: a sheet that opens, a field that accepts text,
 * a confirm that closes the sheet, and a title that never changes.
 *
 * ## Why the assertions read the state flow and not only the row
 *
 * `state.document.title` is what the screen's title bar renders and what the library row beside it
 * shows. Asserting on the database row alone would pass with a ViewModel that never re-read the
 * document, and the two disagreeing is a real bug: the rename succeeds and the screen keeps the old
 * name until it is reopened. So every assertion here reads the value the screen would draw, and the one
 * that matters most reads the row as well to show the two agree.
 *
 * ## The dispatcher setup, which is not boilerplate
 *
 * `viewModelScope` is built on `Dispatchers.Main`, which a plain JVM test does not have, so the test
 * dispatcher is installed as main for the duration — the same shape `SearchViewModelTest` uses. It is
 * `UnconfinedTestDispatcher`, so a `launch` runs its body immediately rather than being queued behind a
 * scheduler the test would then have to advance, and `state.value` is therefore settled by the time the
 * next line runs. A `StandardTestDispatcher` here produces `No value produced in 3s` from a flow
 * assertion rather than a useful failure, because the work is sitting in a queue nobody drains.
 */
class DocumentDetailsTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /**
     * Two test dispatchers, deliberately.
     *
     * `mainDispatcher` is installed as `Dispatchers.Main` because that is what `viewModelScope` reads.
     * The [AppDispatchers] the repository is given is a second, unconfined one, because the repository
     * resolves its own `io` context — and making it the same instance as `Main` would hide a
     * `withContext(io)` that happened to be wrong.
     */
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun installMainDispatcher() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private val store = FakeDocumentStore()

    private val dispatchers: AppDispatchers = object : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    /**
     * Built lazily, and that is load-bearing rather than stylistic.
     *
     * JUnit **constructs the test class before it runs the `@Rule`s**, so reading `temp.store` at field
     * initialisation time hits a `lateinit` that has not been set and fails every test in the class with
     * `UninitializedPropertyAccessException: lateinit property root has not been initialized` — a message
     * that names the rule and not the ordering.
     */
    private val repository: DocumentRepository by lazy {
        DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
    }
    private val actions by lazy { DocumentActions(repository, dispatchers) }

    @Test
    fun `a rename reaches the screen that is already showing the document`() = runTest {
        val documentId = seedDocument(title = "Scan 7 Oct 2026 14:05")
        val viewModel = viewModelFor(documentId, repository, actions)
        assertEquals(
            "Scan 7 Oct 2026 14:05",
            viewModel.state.value.document?.title,
            "the document is loaded before the sheet is opened, so the rest of this test is about the " +
                "rename rather than about the load",
        )

        viewModel.onAction(DocumentAction.Rename("Bank statement"))

        assertEquals(
            "Bank statement",
            viewModel.state.value.document?.title,
            "the rename has to arrive through the observed document, not only in the database. A " +
                "ViewModel that renamed the row and kept its own copy would leave the screen's title " +
                "bar showing the old name until it was reopened.",
        )
        assertEquals(
            "Bank statement",
            store.documentRow(documentId.value)?.title,
            "and the row is what survives a restart",
        )
    }

    @Test
    fun `the details sheet opens and closes on its own state`() = runTest {
        val viewModel = viewModelFor(seedDocument(), repository, actions)

        assertFalse(viewModel.state.value.detailsVisible, "the sheet starts closed")

        viewModel.onAction(DocumentAction.ToggleDetails)
        assertTrue(viewModel.state.value.detailsVisible, "the details action opens it")

        viewModel.onAction(DocumentAction.ToggleDetails)
        assertFalse(viewModel.state.value.detailsVisible, "the same action closes it, because it is a toggle")

        viewModel.onAction(DocumentAction.ToggleDetails)
        viewModel.onAction(DocumentAction.DismissDetails)
        assertFalse(
            viewModel.state.value.detailsVisible,
            "dismiss is not a toggle: it closes the sheet whatever state it is in, which is what a scrim " +
                "tap and a back press both need",
        )
    }

    @Test
    fun `the rename sheet closes once the title is written`() = runTest {
        val viewModel = viewModelFor(seedDocument(), repository, actions)

        viewModel.onAction(DocumentAction.ShowRename)
        assertTrue(viewModel.state.value.renameVisible, "the details sheet's Rename row opens the editor")

        viewModel.onAction(DocumentAction.DismissRename)
        assertFalse(viewModel.state.value.renameVisible, "and cancelling closes it")

        viewModel.onAction(DocumentAction.ShowRename)
        viewModel.onAction(DocumentAction.Rename("Receipts 2026"))
        assertFalse(
            viewModel.state.value.renameVisible,
            "a confirmed rename closes the editor. A sheet that stayed open would look like the write " +
                "failed.",
        )
    }

    @Test
    fun `the details sheet reports the page count the database holds`() = runTest {
        val documentId = seedDocument(title = "Two pages")

        // Added through the repository, not seeded, and that is the point of the test.
        //
        // `Document.pageCount` is a **denormalised column** that `DocumentDao.refreshCounters` maintains
        // with a correlated subquery — `pageCount = (SELECT COUNT(*) FROM page WHERE …)`. Seeding page
        // rows directly leaves the column at whatever the document row was created with, and the first
        // version of this test did exactly that and failed with `Expected <2>, actual <0>`. The failure
        // was the test's fault, but it is worth keeping as a note: **any new code path that inserts a
        // page must go through `addPage`**, because a page written straight to the table is invisible to
        // the sheet and to the document grid's counter.
        addPage(documentId, index = 0)
        addPage(documentId, index = 1)
        val viewModel = viewModelFor(documentId, repository, actions)

        val document = viewModel.state.value.document
        assertNotNull(document, "the document must be readable for the sheet to render at all")
        assertEquals(
            2,
            document.pageCount,
            "the sheet's Pages row reads this field, so it has to agree with the pages the grid shows",
        )
        assertEquals(2, viewModel.state.value.pages.size, "and both pages are loaded for the grid")
    }

    @Test
    fun `a blank title leaves the document named as it was`() = runTest {
        val documentId = seedDocument(title = "Keep me")
        val viewModel = viewModelFor(documentId, repository, actions)

        viewModel.onAction(DocumentAction.Rename("   "))

        assertEquals(
            "Keep me",
            store.documentRow(documentId.value)?.title,
            "an empty title is refused by DocumentActions rather than stored. The sheet still closes — " +
                "this ViewModel carries no error channel yet — so the assertion that matters is that " +
                "the name on disk is unchanged.",
        )
    }

    @Test
    fun `a colour label set from the details sheet reaches the screen and the row, and its notice takes the old one back`() = runTest {
        val documentId = seedDocument(title = "Receipt")
        val viewModel = viewModelFor(documentId, repository, actions)

        viewModel.onAction(DocumentAction.SetColor(DocumentColor.SAGE))
        assertEquals(DocumentColor.SAGE, viewModel.state.value.document?.color, "the sheet reads the colour it shows from here")
        assertEquals("SAGE", store.documentRow(documentId.value)?.color, "and the row is what survives a restart")
        assertEquals(MoveNotice.Kind.COLORED, viewModel.state.value.notice?.kind)

        viewModel.onAction(DocumentAction.SetColor(DocumentColor.PLUM))
        assertEquals("PLUM", store.documentRow(documentId.value)?.color)

        // The second change's undo puts back what the document had before it, which was SAGE.
        viewModel.state.value.notice?.undo?.invoke()
        assertEquals("SAGE", store.documentRow(documentId.value)?.color, "undo restores the colour the change replaced")
    }

    @Test
    fun `clearing the colour label is undoable and gives the colour back`() = runTest {
        val documentId = seedDocument(title = "Letter")
        val viewModel = viewModelFor(documentId, repository, actions)
        viewModel.onAction(DocumentAction.SetColor(DocumentColor.CLAY))
        viewModel.onAction(DocumentAction.NoticeShown)

        viewModel.onAction(DocumentAction.SetColor(null))
        assertNull(store.documentRow(documentId.value)?.color, "no colour label is stored as null, not as a name")

        viewModel.state.value.notice?.undo?.invoke()
        assertEquals("CLAY", store.documentRow(documentId.value)?.color)
    }

    // ---------------------------------------------------------------- fixtures

    private fun seedDocument(title: String = DEFAULT_TITLE): DocumentId {
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = title,
                docType = "document",
                typeConfidence = null,
                pageCount = 0,
                sizeBytes = 0,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = CREATED_AT,
                updatedAt = CREATED_AT,
                trashedAt = null,
                isDraft = false,
            ),
        )
        return documentId
    }

    /**
     * Adds a page the way the camera does — through the repository, so the counters are refreshed.
     *
     * The original is a path rather than a file: `addPage` records what the caller already wrote and does
     * not read it, and the counter under test counts rows.
     */
    private suspend fun addPage(documentId: DocumentId, index: Int) {
        val pageId = Ids.page()
        repository.addPage(
            documentId = documentId,
            originalPath = temp.store.originalFile(documentId, pageId).absolutePath,
            originalHash = "hash-$index",
            engineVersion = "test",
            pageId = pageId,
        )
    }

    private companion object {
        const val CREATED_AT = 1_700_000_000_000L
        const val DEFAULT_TITLE = "Scan 7 Oct 2026 14:05"
    }
}

/**
 * A ViewModel whose state flow is already live, which every test in this file needs.
 *
 * `DocumentViewModel.state` is `stateIn(…, SharingStarted.WhileSubscribed(5_000))`, so **it collects
 * nothing until something subscribes** — until then `.value` is only the `initialValue`. A test that
 * runs `onAction` and reads `.value` is therefore reading `DocumentUiState()` and reporting
 * `document = null`, `detailsVisible = false` however well the ViewModel works. That is not a
 * hypothetical: it is what the first version of this file did, and it produced four failures whose
 * messages all described the ViewModel as broken when the test was.
 *
 * It is an extension on [TestScope] because `backgroundScope` is: that scope is cancelled when the test
 * ends, so the collector cannot outlive the test and leak into the next one.
 */
private suspend fun TestScope.viewModelFor(
    documentId: DocumentId,
    repository: DocumentRepository,
    actions: DocumentActions,
): DocumentViewModel {
    val viewModel =
        DocumentViewModel(
            documentId,
            repository,
            actions,
            noOcr(),
            noFields(repository),
            noExtracted(),
            PageMoves(repository),
            noSeparators(),
            noCustomFields(),
            suggestionActionsOver(repository),
            trashOver(repository),
        )
    backgroundScope.launch { viewModel.state.collect { } }
    // `UnconfinedTestDispatcher` runs the collector to its first suspension eagerly, but the combine
    // that feeds `state` is built from two flows and completes a step later — so one yield is what
    // makes `.value` the loaded state rather than the initial one.
    yield()
    return viewModel
}
