// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.domain.money.MoneyActions
import app.openscanner.core.domain.money.ReadToLedger
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.FinancialRead
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Why a read could not be shown or filed. */
enum class ReadProblem { NO_DOCUMENT, NOT_AN_INVOICE, NO_TOTAL, STORAGE }

/**
 * What the read screen shows: the read (once there is one), the document it is about, the library's documents to choose from while none
 * is chosen, and the ledger entry the read was filed as, until it is undone.
 */
data class FinancialReadUiState(
    val documentId: DocumentId? = null,
    val fromFile: Boolean = false,
    val read: FinancialRead? = null,
    val documents: List<Document> = emptyList(),
    val choosing: Boolean = false,
    val filed: ExpenseEntry? = null,
    val problem: ReadProblem? = null,
    val reading: Boolean = false,
    val loaded: Boolean = false,
)

/**
 * The receipt and e-invoice reader (M2 6.2-01, 6.2-02, FR-AI-008, FR-AI-009, FR-CNV-015).
 *
 * A document's read is made from its text and its barcode and kept with it; a file's read is shown only. Filing the read as a ledger
 * entry is the person's act: [file] writes the entry the read suggests, with the document it came from, and [undoFiling] removes it
 * again. A read that failed its checks is shown as flagged, and is filed only when the person files it anyway.
 */
class FinancialReadViewModel(
    private val documentId: String?,
    private val filePath: String?,
    private val actions: MoneyActions,
    private val expenses: ExpenseRepository,
    private val documents: DocumentRepository,
    private val defaultCurrency: String,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val mutableState = MutableStateFlow(FinancialReadUiState())
    val state: StateFlow<FinancialReadUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            launch {
                documents.observeLive().collect { list -> mutableState.update { it.copy(documents = list) } }
            }
            when {
                filePath != null -> readFile(filePath)
                documentId != null -> readDocument(DocumentId(documentId))
                else -> mutableState.update { it.copy(choosing = true, loaded = true) }
            }
        }
    }

    /** Chooses the document to read: the read is made, or kept from an earlier reading, and shown. */
    fun chooseDocument(id: DocumentId) {
        viewModelScope.launch { readDocument(id) }
    }

    /** Opens the document list again, so another document can be read. */
    fun chooseAnother() {
        mutableState.update { it.copy(choosing = true, read = null, filed = null, problem = null) }
    }

    /** Reads the document again from its text, for when its pages were read again. */
    fun readAgain() {
        val id = mutableState.value.documentId ?: return
        viewModelScope.launch { readDocument(id) }
    }

    private suspend fun readDocument(id: DocumentId) {
        mutableState.update { it.copy(reading = true, choosing = false, documentId = id, fromFile = false, problem = null) }
        val read = actions.readDocument(id)
        val filed = expenses.entriesOfDocument(id).firstOrNull()
        mutableState.update {
            it.copy(
                read = read,
                filed = filed,
                reading = false,
                loaded = true,
                problem = if (read == null) ReadProblem.NO_DOCUMENT else null,
            )
        }
    }

    private suspend fun readFile(path: String) {
        mutableState.update { it.copy(reading = true, fromFile = true, loaded = false) }
        val read = actions.readInvoiceFile(path)
        mutableState.update {
            it.copy(
                read = read,
                reading = false,
                loaded = true,
                problem = if (read == null) ReadProblem.NOT_AN_INVOICE else null,
            )
        }
    }

    /**
     * Files the read as a ledger entry, with the document it came from when there is one. A read with no total has nothing to file, and
     * the person is told so.
     */
    fun file() {
        val current = mutableState.value
        val read = current.read ?: return
        val draft = ReadToLedger.draft(
            read = read,
            documentId = current.documentId,
            defaultCurrency = defaultCurrency,
            fallbackVendor = "",
            fallbackDate = today(),
        )
        if (draft == null) {
            mutableState.update { it.copy(problem = ReadProblem.NO_TOTAL) }
            return
        }
        viewModelScope.launch {
            expenses.add(draft).fold(
                onSuccess = { entry -> mutableState.update { it.copy(filed = entry, problem = null) } },
                onFailure = { mutableState.update { it.copy(problem = ReadProblem.STORAGE) } },
            )
        }
    }

    /** Removes the entry the read was filed as. */
    fun undoFiling() {
        val entry = mutableState.value.filed ?: return
        viewModelScope.launch {
            expenses.delete(entry.id).onSuccess { mutableState.update { it.copy(filed = null) } }
        }
    }
}
