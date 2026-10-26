// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.money.ExpenseDraft
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.domain.money.ReadToLedger
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.ExpenseId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Currency
import java.util.Locale

/** The fields of an entry the form edits. */
enum class ExpenseField { VENDOR, DATE, AMOUNT, CURRENCY, TAX, NOTE }

/** Why a form cannot be saved, or why a change did not happen. The screen words each one. */
enum class FormProblem { VENDOR, DATE, AMOUNT, CURRENCY, TAX, CATEGORY, NOT_FOUND, STORAGE, RESTORE }

/** The entry form: what the fields hold, the categories to choose from, and what, if anything, is wrong with them. */
data class ExpenseFormState(
    val entryId: ExpenseId? = null,
    val documentId: DocumentId? = null,
    val vendor: String = "",
    val date: String = "",
    val amount: String = "",
    val currency: String = "",
    val tax: String = "",
    val categoryId: ExpenseCategoryId? = null,
    val note: String = "",
    val categories: List<ExpenseCategory> = emptyList(),
    val problem: FormProblem? = null,
    /** True when the form was filled from what the document's text said, so the person knows to check it. */
    val prefilled: Boolean = false,
    val saved: Boolean = false,
    /** True while a save is being written, so a second tap on Save does not write the entry twice. */
    val saving: Boolean = false,
    /** The entry a delete removed, until the undo is taken or the screen closes. */
    val deleted: ExpenseEntry? = null,
    val loaded: Boolean = false,
) {
    val isNew: Boolean get() = entryId == null
}

/**
 * The add and change form of one ledger entry (M2 6.2-03, FR-AI-012).
 *
 * A new entry opens on today's date and the locale's currency. An entry opened from a document is filled from that document's read, and
 * the form says so: the read is a suggestion, and nothing is saved until the person presses Save. A field the form cannot read is named
 * as the problem and nothing is written; a delete keeps the row so the undo can put it back.
 */
class ExpenseEditorViewModel(
    private val entryId: String?,
    private val documentId: String?,
    private val expenses: ExpenseRepository,
    private val reads: FinancialReadRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val defaultCurrency: String = localeCurrency(Locale.getDefault()),
) : ViewModel() {
    private val mutableState = MutableStateFlow(ExpenseFormState())
    val state: StateFlow<ExpenseFormState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            expenses.ensureBuiltInCategories()
            launch {
                expenses.observeCategories().collect { list -> mutableState.update { it.copy(categories = list) } }
            }
            load()
        }
    }

    private suspend fun load() {
        val id = entryId
        val document = documentId?.let { DocumentId(it) }
        if (id != null) {
            val entry = expenses.entry(ExpenseId(id))
            if (entry == null) {
                mutableState.update { it.copy(problem = FormProblem.NOT_FOUND, loaded = true) }
            } else {
                mutableState.update { it.copy(loaded = true).withEntry(entry) }
            }
            return
        }
        // A receipt that already has an entry is opened for editing, so the same receipt is never filed twice.
        val filed = document?.let { expenses.entriesOfDocument(it).firstOrNull() }
        if (filed != null) {
            mutableState.update { it.copy(loaded = true).withEntry(filed) }
            return
        }
        val read = document?.let { reads.read(it) }
        val draft = read?.let {
            ReadToLedger.draft(
                read = it,
                documentId = document,
                defaultCurrency = defaultCurrency,
                fallbackVendor = "",
                fallbackDate = today(),
            )
        }
        mutableState.update { current ->
            if (draft != null) {
                current.copy(loaded = true, documentId = document).withDraft(draft, prefilled = true)
            } else {
                // No total was read, so there is no entry to suggest; what was read still fills its fields, or "Edit first" opened a
                // blank form in the default currency after the read had shown the vendor and EUR.
                val readDate = read?.date?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                current.copy(
                    loaded = true,
                    documentId = document,
                    vendor = read?.vendor?.value?.takeIf { it.isNotBlank() }.orEmpty(),
                    date = (readDate ?: today()).toString(),
                    currency = read?.currency?.value?.uppercase() ?: defaultCurrency,
                    prefilled = read != null && (read.vendor != null || read.currency != null || readDate != null),
                )
            }
        }
    }

    fun onField(field: ExpenseField, value: String) {
        mutableState.update { current ->
            when (field) {
                ExpenseField.VENDOR -> current.copy(vendor = value)
                ExpenseField.DATE -> current.copy(date = value)
                ExpenseField.AMOUNT -> current.copy(amount = value)
                ExpenseField.CURRENCY -> current.copy(currency = value)
                ExpenseField.TAX -> current.copy(tax = value)
                ExpenseField.NOTE -> current.copy(note = value)
            }.copy(problem = null)
        }
    }

    fun pickCategory(id: ExpenseCategoryId?) {
        mutableState.update { it.copy(categoryId = id) }
    }

    /**
     * Makes a category the person named and files this entry under it. A name another category already has is refused.
     * [onAdded] runs once the category exists, so the screen clears its name field only then and keeps a refused name.
     */
    fun addCategory(name: String, onAdded: () -> Unit = {}) {
        viewModelScope.launch {
            expenses.addCategory(name).fold(
                onSuccess = { category ->
                    mutableState.update { it.copy(categoryId = category.id, problem = null) }
                    onAdded()
                },
                onFailure = { fail(FormProblem.CATEGORY) },
            )
        }
    }

    /** Checks the fields and writes the entry: a new one, or the change to the one this form opened. Nothing is written when a field is wrong. */
    fun save() {
        val current = mutableState.value
        // A save already in flight owns the form: a second tap would write the entry again, as its id is set only after the write.
        if (current.saving) return
        val date = MoneyFormat.parseDate(current.date)
        if (date == null) return fail(FormProblem.DATE)
        val currency = MoneyFormat.parseCurrency(current.currency) ?: return fail(FormProblem.CURRENCY)
        val amount = MoneyFormat.parse(current.amount, currency)?.takeIf { it >= 0 } ?: return fail(FormProblem.AMOUNT)
        val tax = if (current.tax.isBlank()) {
            null
        } else {
            MoneyFormat.parse(current.tax, currency)?.takeIf { it >= 0 } ?: return fail(FormProblem.TAX)
        }
        val draft = ExpenseDraft(
            vendor = current.vendor,
            occurredOn = date,
            amountMinor = amount,
            taxMinor = tax,
            currency = currency,
            categoryId = current.categoryId,
            note = current.note,
            documentId = current.documentId,
        )
        mutableState.update { it.copy(saving = true) }
        viewModelScope.launch {
            val result: OsResult<ExpenseEntry> = current.entryId?.let { expenses.update(it, draft) } ?: expenses.add(draft)
            result.fold(
                onSuccess = { entry ->
                    mutableState.update { it.copy(entryId = entry.id, saved = true, problem = null, saving = false) }
                },
                onFailure = { error ->
                    mutableState.update { it.copy(saving = false) }
                    fail(problemOf(error))
                },
            )
        }
    }

    /** Removes the entry this form opened. The row is kept for [undoDelete]. */
    fun delete() {
        val id = mutableState.value.entryId ?: return
        viewModelScope.launch {
            expenses.delete(id).onSuccess { row -> mutableState.update { it.copy(deleted = row) } }
        }
    }

    /**
     * Puts the deleted entry back. When the row cannot be written back, the form keeps what it held as a new, unsaved entry and says so,
     * so the person sees that the entry is gone and a Save files it again.
     */
    fun undoDelete() {
        val row = mutableState.value.deleted ?: return
        viewModelScope.launch {
            expenses.restore(row).fold(
                onSuccess = { mutableState.update { it.copy(deleted = null, entryId = row.id, saved = false) } },
                onFailure = {
                    mutableState.update { it.copy(deleted = null, entryId = null, saved = false, problem = FormProblem.RESTORE) }
                },
            )
        }
    }

    private fun fail(problem: FormProblem) {
        mutableState.update { it.copy(problem = problem) }
    }

    private fun problemOf(error: OsError): FormProblem = when (error) {
        is OsError.Failed -> when (error.messageKey) {
            "error_expense_needs_vendor" -> FormProblem.VENDOR
            "error_money_negative" -> FormProblem.AMOUNT
            "error_money_currency" -> FormProblem.CURRENCY
            else -> FormProblem.STORAGE
        }
        OsError.NotFound -> FormProblem.NOT_FOUND
        else -> FormProblem.STORAGE
    }

    private fun ExpenseFormState.withEntry(entry: ExpenseEntry): ExpenseFormState = copy(
        entryId = entry.id,
        documentId = entry.documentId,
        vendor = entry.vendor,
        date = entry.occurredOn.toString(),
        amount = MoneyFormat.editable(entry.amountMinor, entry.currency),
        currency = entry.currency,
        tax = entry.taxMinor?.let { MoneyFormat.editable(it, entry.currency) }.orEmpty(),
        categoryId = entry.categoryId,
        note = entry.note,
    )

    private fun ExpenseFormState.withDraft(draft: ExpenseDraft, prefilled: Boolean): ExpenseFormState = copy(
        vendor = draft.vendor,
        date = draft.occurredOn.toString(),
        amount = MoneyFormat.editable(draft.amountMinor, draft.currency),
        currency = draft.currency,
        tax = draft.taxMinor?.let { MoneyFormat.editable(it, draft.currency) }.orEmpty(),
        categoryId = draft.categoryId,
        note = draft.note,
        prefilled = prefilled,
    )
}

/** The currency of a locale, as its ISO code, or EUR when the platform does not name one. */
fun localeCurrency(locale: Locale): String = runCatching { Currency.getInstance(locale).currencyCode }.getOrDefault("EUR")
