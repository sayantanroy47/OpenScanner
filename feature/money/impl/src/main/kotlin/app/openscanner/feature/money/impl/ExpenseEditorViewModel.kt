// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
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
import java.time.LocalDate
import java.util.Currency
import java.util.Locale

/** The fields of an entry the form edits. */
enum class ExpenseField { VENDOR, DATE, AMOUNT, CURRENCY, TAX, NOTE }

/** Why a form cannot be saved, or why a change did not happen. The screen words each one. */
enum class FormProblem { VENDOR, DATE, AMOUNT, CURRENCY, TAX, CATEGORY, NOT_FOUND, STORAGE, RESTORE, DELETE }

/** The amounts a form was filled with: the currency, the text each amount field showed, and the minor units that text came from. */
private data class FilledAmounts(
    val currency: String,
    val amount: String,
    val amountMinor: Long,
    val tax: String,
    val taxMinor: Long?,
)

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
    /** True while a save or a delete is being written, so a second tap does not write or remove the entry twice. */
    val saving: Boolean = false,
    /** The entry a delete removed, until the undo is taken or the screen closes. */
    val deleted: ExpenseEntry? = null,
    val loaded: Boolean = false,
    /** True when the receipt printed no currency, so the currency shown is the one the form assumed (A12c-213). */
    val currencyAssumed: Boolean = false,
    /** True once the person has changed a field, so leaving the form asks before it discards the change (A12c-216). */
    val changed: Boolean = false,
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
    /** The locale the dates and amounts are shown and typed in (A12c-212). */
    private val locale: Locale = Locale.getDefault(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(ExpenseFormState())
    val state: StateFlow<ExpenseFormState> = mutableState.asStateFlow()

    /** The amounts as the form was filled, so a field the person did not change is saved as the value it came from. */
    private var filled: FilledAmounts? = null

    init {
        // A store that throws while the form opens shows the form's storage message, with the form open and blank (A12d-005).
        launchGuarded("the expense form failed to open", onFailure = { storageFailed() }) {
            expenses.ensureBuiltInCategories()
            launchGuarded("the categories failed to load", onFailure = {}) {
                expenses.observeCategories().collect { list -> mutableState.update { it.copy(categories = list) } }
            }
            load()
        }
    }

    private fun storageFailed() {
        mutableState.update { it.copy(saving = false, loaded = true, problem = FormProblem.STORAGE) }
    }

    private suspend fun load() {
        val id = entryId
        val document = documentId?.let { DocumentId(it) }
        if (id != null) {
            val entry = expenses.entry(ExpenseId(id))
            if (entry == null) {
                mutableState.update { it.copy(problem = FormProblem.NOT_FOUND, loaded = true) }
            } else {
                filled = filledOf(entry.currency, entry.amountMinor, entry.taxMinor)
                mutableState.update { it.copy(loaded = true).withEntry(entry) }
            }
            return
        }
        // A receipt that already has an entry is opened for editing, so the same receipt is never filed twice.
        val filed = document?.let { expenses.entriesOfDocument(it).firstOrNull() }
        if (filed != null) {
            // Its amounts are kept as they were filed, as an entry opened by its id keeps them (R11b-011).
            filled = filledOf(filed.currency, filed.amountMinor, filed.taxMinor)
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
            )
        }
        draft?.let { filled = filledOf(it.currency, it.amountMinor, it.taxMinor) }
        mutableState.update { current ->
            if (draft != null) {
                current.copy(
                    loaded = true,
                    documentId = document,
                    currencyAssumed = read?.currency == null,
                ).withDraft(draft, prefilled = true)
            } else {
                // No total was read, so there is no entry to suggest; what was read still fills its fields, or "Edit first" opened a
                // blank form in the default currency after the read had shown the vendor and EUR. A receipt with no date leaves the
                // date blank for the person to enter (A12c-214); only a new entry that was not read starts on today.
                val readDate = read?.date?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                current.copy(
                    loaded = true,
                    documentId = document,
                    vendor = read?.vendor?.value?.takeIf { it.isNotBlank() }.orEmpty(),
                    date = (readDate ?: today().takeIf { read == null })?.let { MoneyFormat.dateText(it, locale) }.orEmpty(),
                    currency = read?.currency?.value?.uppercase() ?: defaultCurrency,
                    // A new entry in a locale that names no currency is in the fallback currency, and the form says so (R11b-010).
                    currencyAssumed = if (read == null) !localeHasCurrency(locale) else read.currency == null,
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

                // A currency the person types is the one meant, so the note that it was assumed goes.
                ExpenseField.CURRENCY -> current.copy(currency = value, currencyAssumed = false)

                ExpenseField.TAX -> current.copy(tax = value)

                ExpenseField.NOTE -> current.copy(note = value)
            }.copy(problem = null, changed = true)
        }
    }

    fun pickCategory(id: ExpenseCategoryId?) {
        mutableState.update { it.copy(categoryId = id, changed = true) }
    }

    /**
     * Makes a category the person named and files this entry under it. A name another category already has is refused.
     * [onAdded] runs once the category exists, so the screen clears its name field only then and keeps a refused name.
     */
    fun addCategory(name: String, onAdded: () -> Unit = {}) {
        launchGuarded("adding the category failed", onFailure = { fail(FormProblem.CATEGORY) }) {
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
        val date = MoneyFormat.parseDate(current.date, locale)
        if (date == null) return fail(FormProblem.DATE)
        val currency = MoneyFormat.parseCurrency(current.currency) ?: return fail(FormProblem.CURRENCY)
        // A field the person did not change keeps the value it was filled with. Its text is not read back: a three-decimal currency
        // shows `12.500`, which reads back as twelve thousand five hundred, so reading it again would multiply the amount by a thousand.
        val shown = filled?.takeIf { it.currency == currency }
        // A minus sign makes a refund or a credit note, which nets the period's total; the repository checks that its tax agrees.
        val amount = shown?.takeIf { it.amount == current.amount }?.amountMinor
            ?: MoneyFormat.parse(current.amount, currency)
            ?: return fail(FormProblem.AMOUNT)
        val tax = if (current.tax.isBlank()) {
            null
        } else {
            shown?.takeIf { it.tax == current.tax }?.taxMinor
                ?: MoneyFormat.parse(current.tax, currency)
                ?: return fail(FormProblem.TAX)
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
        launchGuarded(
            "saving the expense failed",
            onFailure = { mutableState.update { it.copy(saving = false, problem = FormProblem.STORAGE) } },
        ) {
            val result: OsResult<ExpenseEntry> = current.entryId?.let { expenses.update(it, draft) } ?: expenses.add(draft)
            result.fold(
                onSuccess = { entry ->
                    mutableState.update { it.copy(entryId = entry.id, saved = true, problem = null, saving = false, changed = false) }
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
        val current = mutableState.value
        val id = current.entryId ?: return
        // A save or a delete already in flight owns the form, so a second tap does not ask the store for the entry again.
        if (current.saving || current.deleted != null) return
        mutableState.update { it.copy(saving = true) }
        launchGuarded("deleting the expense failed", onFailure = {
            mutableState.update { it.copy(saving = false, problem = FormProblem.DELETE) }
        }) {
            expenses.delete(id).fold(
                onSuccess = { row -> mutableState.update { it.copy(deleted = row, saving = false) } },
                onFailure = { error ->
                    mutableState.update { it.copy(saving = false) }
                    // An entry that is already gone is the case the screen words as no longer there, not as a failed delete.
                    fail(if (error == OsError.NotFound) FormProblem.NOT_FOUND else FormProblem.DELETE)
                },
            )
        }
    }

    /**
     * Puts the deleted entry back. When the row cannot be written back, the form keeps what it held as a new, unsaved entry and says so,
     * so the person sees that the entry is gone and a Save files it again.
     */
    fun undoDelete() {
        val row = mutableState.value.deleted ?: return
        launchGuarded("restoring the expense failed", onFailure = {
            mutableState.update { it.copy(deleted = null, entryId = null, saved = false, problem = FormProblem.RESTORE) }
        }) {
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
            "error_expense_needs_date" -> FormProblem.DATE
            "error_money_negative" -> FormProblem.AMOUNT
            "error_money_tax_sign" -> FormProblem.TAX
            "error_money_currency" -> FormProblem.CURRENCY
            else -> FormProblem.STORAGE
        }

        OsError.NotFound -> FormProblem.NOT_FOUND

        else -> FormProblem.STORAGE
    }

    private fun filledOf(currency: String, amountMinor: Long, taxMinor: Long?): FilledAmounts = FilledAmounts(
        currency = currency,
        amount = MoneyFormat.editable(amountMinor, currency, locale),
        amountMinor = amountMinor,
        tax = taxMinor?.let { MoneyFormat.editable(it, currency, locale) }.orEmpty(),
        taxMinor = taxMinor,
    )

    private fun ExpenseFormState.withEntry(entry: ExpenseEntry): ExpenseFormState = copy(
        entryId = entry.id,
        documentId = entry.documentId,
        vendor = entry.vendor,
        date = MoneyFormat.dateText(entry.occurredOn, locale),
        amount = MoneyFormat.editable(entry.amountMinor, entry.currency, locale),
        currency = entry.currency,
        tax = entry.taxMinor?.let { MoneyFormat.editable(it, entry.currency, locale) }.orEmpty(),
        categoryId = entry.categoryId,
        note = entry.note,
    )

    private fun ExpenseFormState.withDraft(draft: ExpenseDraft, prefilled: Boolean): ExpenseFormState = copy(
        vendor = draft.vendor,
        date = draft.occurredOn?.let { MoneyFormat.dateText(it, locale) }.orEmpty(),
        amount = MoneyFormat.editable(draft.amountMinor, draft.currency, locale),
        currency = draft.currency,
        tax = draft.taxMinor?.let { MoneyFormat.editable(it, draft.currency, locale) }.orEmpty(),
        categoryId = draft.categoryId,
        note = draft.note,
        prefilled = prefilled,
    )
}

/** Whether [locale] names a currency of its own. A locale with no region, or a region with no currency, has none (A12c-213). */
fun localeHasCurrency(locale: Locale): Boolean = runCatching { Currency.getInstance(locale) }.isSuccess

/**
 * The currency of a locale's region, as its ISO code. A locale with no region, or a region with no currency of its own, has none to give, so
 * the form uses [FALLBACK_CURRENCY] and says it was assumed. The person can change it for each expense (A12c-213).
 */
fun localeCurrency(locale: Locale): String = runCatching { Currency.getInstance(locale).currencyCode }.getOrDefault(FALLBACK_CURRENCY)

/** The currency a form assumes where the locale names none: the one most payments are made in, which the form flags as assumed. */
const val FALLBACK_CURRENCY: String = "USD"
