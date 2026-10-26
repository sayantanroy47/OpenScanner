// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.extract.MrzParser
import app.openscanner.core.model.DocumentType
import app.openscanner.core.testing.trashOver
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** M1 1.14: the document screen shows what was read off a card or a passport, and opens and closes its sheet. */
class DocumentFieldsViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val fields = DocumentFieldsRepository(store.documentFields, dispatchers)
    private val stage by lazy { DocumentFieldsStage(repository, noOcr(), fields) }
    private val actions by lazy { DocumentActions(repository, dispatchers) }

    @Before
    fun main() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    private suspend fun kotlinx.coroutines.test.TestScope.viewModelFor(type: DocumentType): DocumentViewModel {
        val document = repository.create(title = "Card", docType = type)
        val viewModel =
            DocumentViewModel(
                document.id, repository, actions, noOcr(), stage, noExtracted(), PageMoves(repository), noSeparators(),
                noCustomFields(), suggestionActionsOver(repository), trashOver(repository),
            )
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        return viewModel
    }

    @Test
    fun a_document_with_nothing_read_has_no_fields_and_its_sheet_is_closed() = runTest {
        val viewModel = viewModelFor(DocumentType.BUSINESS_CARD)

        assertNull(viewModel.state.value.fields)
        assertFalse(viewModel.state.value.fieldsVisible)
    }

    @Test
    fun fields_that_were_kept_reach_the_state_and_the_sheet_opens_and_closes() = runTest {
        val viewModel = viewModelFor(DocumentType.BUSINESS_CARD)
        val id = viewModel.state.value.document!!.id
        fields.save(id, DocumentFields.Contact(ContactDraft(name = "Priya Raman")))
        yield()

        val kept = viewModel.state.value.fields as DocumentFields.Contact
        assertEquals("Priya Raman", kept.draft.name)

        viewModel.onAction(DocumentAction.ShowFields)
        assertTrue(viewModel.state.value.fieldsVisible)
        viewModel.onAction(DocumentAction.DismissFields)
        assertFalse(viewModel.state.value.fieldsVisible)
    }

    @Test
    fun opening_the_fields_closes_the_details_sheet_they_were_opened_from() = runTest {
        val viewModel = viewModelFor(DocumentType.PASSPORT)
        viewModel.onAction(DocumentAction.ToggleDetails)
        assertTrue(viewModel.state.value.detailsVisible)

        viewModel.onAction(DocumentAction.ShowFields)

        assertFalse(viewModel.state.value.detailsVisible)
        assertTrue(viewModel.state.value.fieldsVisible)
    }

    @Test
    fun a_passports_zone_reaches_the_state_with_its_check_digits() = runTest {
        val viewModel = viewModelFor(DocumentType.PASSPORT)
        val id = viewModel.state.value.document!!.id
        val zone = MrzParser.parse(
            listOf(
                "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
                "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
            ),
        )!!
        fields.save(id, DocumentFields.Passport(zone))
        yield()

        val kept = viewModel.state.value.fields as DocumentFields.Passport
        assertTrue(kept.mrz.allValid)
        assertEquals("ERIKSSON", kept.mrz.surname)
    }

    @Test
    fun reading_again_with_no_text_changes_nothing_and_ends() = runTest {
        val viewModel = viewModelFor(DocumentType.PASSPORT)

        viewModel.onAction(DocumentAction.ReadFields)

        assertFalse(viewModel.state.value.fieldsReading)
        assertNull(viewModel.state.value.fields)
    }
}
