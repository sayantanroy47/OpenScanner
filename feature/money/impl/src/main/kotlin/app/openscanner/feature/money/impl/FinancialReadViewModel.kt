// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import app.openscanner.core.common.OsError
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReadToLedger
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Page
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Why a read could not be shown or filed. */
enum class ReadProblem { NO_DOCUMENT, NOT_AN_INVOICE, NO_TOTAL, NO_DATE, STORAGE, READ, DELETE }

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
    /** True while the read is being filed, so a second tap on File does not file the same receipt again. */
    val filing: Boolean = false,
    val loaded: Boolean = false,
    /** The document's pages, in order, for the desk; empty for a file read, which has no page of its own. */
    val pages: List<Page> = emptyList(),
    /** The page on the desk, from 0. */
    val pageIndex: Int = 0,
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
    private val actions: MoneyUseCases,
    private val expenses: ExpenseRepository,
    private val documentList: Flow<List<Document>>,
    private val defaultCurrency: String,
    /** The pages a document has, read for the desk. A file read has none, so the default gives none. */
    private val pagesOf: suspend (DocumentId) -> List<Page> = { emptyList() },
) : ViewModel() {
    private val mutableState = MutableStateFlow(FinancialReadUiState())
    val state: StateFlow<FinancialReadUiState> = mutableState.asStateFlow()

    /** The read on the desk now. A newer choice cancels it, so a slow read cannot land on top of the document chosen after it (A12c-222). */
    private var readJob: Job? = null

    init {
        launchGuarded("the document list failed", onFailure = {}) {
            documentList.collect { list -> mutableState.update { it.copy(documents = list) } }
        }
        val file = filePath
        val document = documentId
        when {
            file != null -> startRead { readFile(file) }
            document != null -> startRead { readDocument(DocumentId(document)) }
            else -> mutableState.update { it.copy(choosing = true, loaded = true) }
        }
    }

    private fun startRead(read: suspend () -> Unit) {
        readJob?.cancel()
        readJob = launchGuarded(
            "the read failed",
            onFailure = { mutableState.update { it.copy(reading = false, loaded = true, problem = ReadProblem.READ) } },
            work = read,
        )
    }

    /** Chooses the document to read: the read is made, or kept from an earlier reading, and shown. */
    fun chooseDocument(id: DocumentId) {
        startRead { readDocument(id) }
    }

    /** Opens the document list again, so another document can be read. */
    fun chooseAnother() {
        // A read still running (Read again, then Choose another) is cancelled, so it cannot land on the list and put it away (R11b-013).
        readJob?.cancel()
        mutableState.update {
            it.copy(
                choosing = true,
                read = null,
                filed = null,
                problem = null,
                pages = emptyList(),
                pageIndex = 0,
                reading = false,
            )
        }
    }

    /** Puts another page of the document on the desk; an index past the last page keeps the nearest one. */
    fun showPage(index: Int) {
        mutableState.update { current -> current.copy(pageIndex = clampedPage(index, current.pages.size)) }
    }

    /** Reads the document again from its text, for when its pages were read again. */
    fun readAgain() {
        val id = mutableState.value.documentId ?: return
        startRead { readDocument(id) }
    }

    /**
     * Reads the document and the entries and pages around it. A reader or a store that throws ends the spinner with the screen's
     * message, and the person can read again; nothing here is allowed to end the app (A12d-005).
     */
    private suspend fun readDocument(id: DocumentId) {
        mutableState.update { it.copy(reading = true, choosing = false, documentId = id, fromFile = false, problem = null) }
        val read = actions.readDocument(id)
        val filed = expenses.entriesOfDocument(id).firstOrNull()
        val pages = pagesOf(id)
        mutableState.update {
            it.copy(
                read = read,
                filed = filed,
                reading = false,
                loaded = true,
                problem = if (read == null) ReadProblem.NO_DOCUMENT else null,
                pages = pages,
                pageIndex = read?.let { found -> clampedPage(firstReadPage(found), pages.size) } ?: 0,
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
     * the person is told so. A read with no date is not filed either: the ledger needs a date, so the person enters it first.
     */
    fun file() {
        val current = mutableState.value
        // A filing already in flight, or a read already filed, is not filed a second time.
        if (current.filing || current.filed != null) return
        val read = current.read ?: return
        val draft = ReadToLedger.draft(
            read = read,
            documentId = current.documentId,
            defaultCurrency = defaultCurrency,
            fallbackVendor = "",
        )
        if (draft == null) {
            mutableState.update { it.copy(problem = ReadProblem.NO_TOTAL) }
            return
        }
        if (draft.occurredOn == null) {
            mutableState.update { it.copy(problem = ReadProblem.NO_DATE) }
            return
        }
        mutableState.update { it.copy(filing = true) }
        launchGuarded(
            "filing the read failed",
            onFailure = { mutableState.update { it.copy(problem = ReadProblem.STORAGE, filing = false) } },
        ) {
            // The receipt may have been filed from another screen since this one loaded; that entry is the one it has.
            val existing = current.documentId?.let { expenses.entriesOfDocument(it).firstOrNull() }
            if (existing != null) {
                mutableState.update { it.copy(filed = existing, problem = null, filing = false) }
            } else {
                expenses.add(draft).fold(
                    onSuccess = { entry -> mutableState.update { it.copy(filed = entry, problem = null, filing = false) } },
                    onFailure = { mutableState.update { it.copy(problem = ReadProblem.STORAGE, filing = false) } },
                )
            }
        }
    }

    /** Removes the entry the read was filed as. */
    fun undoFiling() {
        val entry = mutableState.value.filed ?: return
        launchGuarded("undoing the filing failed", onFailure = { mutableState.update { it.copy(problem = ReadProblem.DELETE) } }) {
            expenses.delete(entry.id).fold(
                onSuccess = { mutableState.update { it.copy(filed = null) } },
                onFailure = { error ->
                    // A filing already gone from the ledger is no longer filed, so the screen stops showing it; any other failure is named.
                    if (error == OsError.NotFound) {
                        mutableState.update { it.copy(filed = null) }
                    } else {
                        mutableState.update { it.copy(problem = ReadProblem.DELETE) }
                    }
                },
            )
        }
    }
}
