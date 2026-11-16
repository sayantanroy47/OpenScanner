// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.database.ExpenseCategoryEntity
import app.openscanner.core.database.ExpenseDao
import app.openscanner.core.database.ExpenseEntryEntity
import app.openscanner.core.model.BuiltInExpenseCategories
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.ExpenseId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.NameSortKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * What the person typed for one ledger entry, before it is checked and stored (FR-AI-012).
 *
 * [amountMinor] is negative for a refund or a credit note, which nets the period's total; its [taxMinor] has the same sign. A null
 * [occurredOn] is a receipt that shows no date: the repository refuses it, so the person must enter one before the entry is saved
 * (A12c-214). The currency is an ISO 4217 code of three capital letters.
 */
data class ExpenseDraft(
    val vendor: String,
    val occurredOn: LocalDate?,
    val amountMinor: Long,
    val taxMinor: Long?,
    val currency: String,
    val categoryId: ExpenseCategoryId?,
    val note: String = "",
    val documentId: DocumentId? = null,
)

/**
 * The expense ledger's categories and entries (M2 6.2-03, FR-AI-012).
 *
 * The built-in categories are kept present by [ensureBuiltInCategories], which only adds the ones that are missing, so a category
 * the person has not touched is never reset. Every write is checked here, not in the screen: a missing date, a tax whose sign
 * disagrees with its amount, a currency that is not a code, or a category name another category already uses is refused with a
 * message key, and nothing is written.
 *
 * Delete returns the row it removed, so the screen can offer an undo that puts back exactly that entry.
 */
class ExpenseRepository(
    private val expenses: ExpenseDao,
    private val dispatchers: AppDispatchers,
    /** The wall clock; a test passes a fixed one. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    fun observeCategories(): Flow<List<ExpenseCategory>> =
        expenses.observeCategories().map { rows -> rows.map(ExpenseCategoryEntity::toDomain) }

    /** The entries dated from [from] to [to], both inclusive, newest first. */
    fun observeEntries(from: LocalDate, to: LocalDate): Flow<List<ExpenseEntry>> =
        expenses.observeBetween(from.toString(), to.toString()).map { rows -> rows.map(ExpenseEntryEntity::toDomain) }

    /** The same entries as [observeEntries], once, oldest first: the report reads the ledger this way. */
    suspend fun between(from: LocalDate, to: LocalDate): List<ExpenseEntry> = withContext(dispatchers.io) {
        expenses.between(from.toString(), to.toString()).map(ExpenseEntryEntity::toDomain)
    }

    suspend fun entry(id: ExpenseId): ExpenseEntry? = withContext(dispatchers.io) {
        expenses.entry(id.value)?.toDomain()
    }

    /** The entries that came from [documentId]: a receipt that already has an entry is not filed twice. */
    suspend fun entriesOfDocument(documentId: DocumentId): List<ExpenseEntry> = withContext(dispatchers.io) {
        expenses.entriesOfDocument(documentId.value).map(ExpenseEntryEntity::toDomain)
    }

    /** Puts the built-in categories in place where they are missing. Safe to call on every open of the ledger. */
    suspend fun ensureBuiltInCategories() = withContext(dispatchers.io) {
        val stamp = now()
        val rows = BuiltInExpenseCategories.keys.mapIndexed { index, key ->
            ExpenseCategoryEntity(
                id = BuiltInExpenseCategories.idOf(key).value,
                builtInKey = key,
                name = BUILT_IN_NAMES.getValue(key),
                sortOrder = index,
                createdAt = stamp,
            )
        }
        expenses.seedCategories(rows)
    }

    /** Adds a category the person made. A name another category already has, in any case, is refused. */
    suspend fun addCategory(name: String): OsResult<ExpenseCategory> = withContext(dispatchers.io) {
        val clean = name.trim()
        if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_category_name_empty"))
        if (categoryNamed(clean) != null) return@withContext OsResult.failure(OsError.Failed("error_category_exists"))
        catchingUnlessCancelled {
            val row = ExpenseCategoryEntity(
                id = Ids.expenseCategory().value,
                builtInKey = null,
                name = clean,
                sortOrder = CUSTOM_SORT,
                createdAt = now(),
            )
            expenses.insertCategory(row)
            row.toDomain()
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_category_add", it)) })
    }

    /** Renames a category the person made. A built-in category keeps its name, which is what the screen shows in every language. */
    suspend fun renameCategory(id: ExpenseCategoryId, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        val row = expenses.category(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        if (row.builtInKey != null) return@withContext OsResult.failure(OsError.Failed("error_category_builtin"))
        val clean = name.trim()
        if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_category_name_empty"))
        val clash = categoryNamed(clean, except = row.id)
        if (clash != null) return@withContext OsResult.failure(OsError.Failed("error_category_exists"))
        catchingUnlessCancelled { expenses.renameCategory(row.id, clean, NameSortKey.of(clean)) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_category_rename", it)) })
    }

    /**
     * The category already called [name] to a person, other than [except]: case does not count, accents do ("Café" is "CAFÉ", "año"
     * is not "ano"). The sort key finds the candidates; [NameSortKey.sameName] decides among them (A14b-006).
     */
    private suspend fun categoryNamed(name: String, except: String? = null): ExpenseCategoryEntity? =
        expenses.categoriesWithSortKey(NameSortKey.of(name)).firstOrNull { it.id != except && NameSortKey.sameName(it.name, name) }

    /** Removes a category the person made. Its entries stay and become uncategorised. A built-in category cannot be removed. */
    suspend fun deleteCategory(id: ExpenseCategoryId): OsResult<Unit> = withContext(dispatchers.io) {
        val row = expenses.category(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        if (row.builtInKey != null) return@withContext OsResult.failure(OsError.Failed("error_category_builtin"))
        catchingUnlessCancelled { expenses.deleteCategory(row.id) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_category_delete", it)) })
    }

    /** Adds an entry from [draft]. The stored entry is returned, with its new id and stamps. */
    suspend fun add(draft: ExpenseDraft): OsResult<ExpenseEntry> = withContext(dispatchers.io) {
        val date = draft.occurredOn ?: return@withContext OsResult.failure(OsError.Failed(ERROR_NEEDS_DATE))
        val problem = validate(draft)
        if (problem != null) return@withContext OsResult.failure(problem)
        val stamp = Instant.fromEpochMilliseconds(now())
        val entry = ExpenseEntry(
            id = Ids.expense(),
            documentId = draft.documentId,
            vendor = draft.vendor.trim(),
            occurredOn = date,
            amountMinor = draft.amountMinor,
            taxMinor = draft.taxMinor,
            currency = draft.currency,
            categoryId = draft.categoryId,
            note = draft.note.trim(),
            createdAt = stamp,
            updatedAt = stamp,
        )
        catchingUnlessCancelled { expenses.insertEntry(entry.toEntity()) }
            .fold({ OsResult.success(entry) }, { OsResult.failure(OsError.Failed("error_expense_add", it)) })
    }

    /** Changes an entry to [draft]. The creation time is kept; the update time is now. */
    suspend fun update(id: ExpenseId, draft: ExpenseDraft): OsResult<ExpenseEntry> = withContext(dispatchers.io) {
        val current = expenses.entry(id.value)?.toDomain() ?: return@withContext OsResult.failure(OsError.NotFound)
        val date = draft.occurredOn ?: return@withContext OsResult.failure(OsError.Failed(ERROR_NEEDS_DATE))
        val problem = validate(draft)
        if (problem != null) return@withContext OsResult.failure(problem)
        val updated = current.copy(
            documentId = draft.documentId,
            vendor = draft.vendor.trim(),
            occurredOn = date,
            amountMinor = draft.amountMinor,
            taxMinor = draft.taxMinor,
            currency = draft.currency,
            categoryId = draft.categoryId,
            note = draft.note.trim(),
            updatedAt = Instant.fromEpochMilliseconds(now()),
        )
        // The update reports the rows it changed: none means the entry was removed between the read and the write, which is not a save.
        catchingUnlessCancelled { expenses.updateEntry(updated.toEntity()) }
            .fold(
                { rows -> if (rows == 0) OsResult.failure(OsError.NotFound) else OsResult.success(updated) },
                { OsResult.failure(OsError.Failed("error_expense_update", it)) },
            )
    }

    /** Removes an entry and returns the row it had, for an undo. */
    suspend fun delete(id: ExpenseId): OsResult<ExpenseEntry> = withContext(dispatchers.io) {
        val row = expenses.entry(id.value)?.toDomain() ?: return@withContext OsResult.failure(OsError.NotFound)
        catchingUnlessCancelled { expenses.deleteEntry(id.value) }
            .fold({ OsResult.success(row) }, { OsResult.failure(OsError.Failed("error_expense_delete", it)) })
    }

    /** Puts back an entry that [delete] removed, exactly as it was. */
    suspend fun restore(entry: ExpenseEntry): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { expenses.insertEntry(entry.toEntity()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_expense_restore", it)) })
    }

    /**
     * The first reason a draft cannot be stored, as a message key, or null when it can. The date is checked by the caller, which
     * needs it non-null. A tax with the opposite sign to the amount is refused: a refund's tax comes back with it, not against it.
     */
    private fun validate(draft: ExpenseDraft): OsError? = when {
        draft.taxMinor != null && draft.taxMinor != 0L && (draft.taxMinor < 0) != (draft.amountMinor < 0) -> {
            OsError.Failed("error_money_tax_sign")
        }

        !CURRENCY_CODE.matches(draft.currency) -> {
            OsError.Failed("error_money_currency")
        }

        draft.vendor.isBlank() && draft.note.isBlank() -> {
            OsError.Failed("error_expense_needs_vendor")
        }

        else -> {
            null
        }
    }

    private companion object {
        /** A category the person made sorts after the built-in ones. */
        const val CUSTOM_SORT: Int = 100

        /** A draft with no date: the person has to enter one, because the ledger holds no entry without a date. */
        const val ERROR_NEEDS_DATE: String = "error_expense_needs_date"

        val CURRENCY_CODE = Regex("""[A-Z]{3}""")
    }
}
