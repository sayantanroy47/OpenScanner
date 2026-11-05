// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.ExpenseCategoryEntity
import app.openscanner.core.database.ExpenseDao
import app.openscanner.core.database.ExpenseEntryEntity
import app.openscanner.core.database.FinancialReadDao
import app.openscanner.core.database.FinancialReadEntity
import app.openscanner.core.database.WarrantyDao
import app.openscanner.core.database.WarrantyEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory stand-ins for the money tables' DAOs (M2 6.2), with the behaviour the SQL gives: a duplicate id or name is refused on insert,
 * a category removed clears the entries that named it, and a range is inclusive on both ends, ordered as the queries order it.
 *
 * The flows are backed by state, so a collector sees each write, as a Room query would.
 */
class FakeMoneyStore {
    private val categoryRows = MutableStateFlow<Map<String, ExpenseCategoryEntity>>(emptyMap())
    private val entryRows = MutableStateFlow<Map<String, ExpenseEntryEntity>>(emptyMap())
    private val warrantyRows = MutableStateFlow<Map<String, WarrantyEntity>>(emptyMap())
    private val readRows = MutableStateFlow<Map<String, FinancialReadEntity>>(emptyMap())

    val expenses: ExpenseDao = object : ExpenseDao {
        override fun observeCategories(): Flow<List<ExpenseCategoryEntity>> =
            categoryRows.map { sortedCategories(it.values) }

        override suspend fun categories(): List<ExpenseCategoryEntity> = sortedCategories(categoryRows.value.values)

        override suspend fun category(id: String): ExpenseCategoryEntity? = categoryRows.value[id]

        override suspend fun categoriesWithSortKey(sortKey: String): List<ExpenseCategoryEntity> =
            categoryRows.value.values.filter { it.sortKey == sortKey }.sortedWith(compareBy({ it.name }, { it.id }))

        override suspend fun seedCategories(categories: List<ExpenseCategoryEntity>) {
            val next = LinkedHashMap(categoryRows.value)
            categories.forEach { row ->
                // The unique index on the name is case-sensitive, so the fake matches it exactly. The repository's case-insensitive
                // check runs before the insert, through the sort key (schema 29) and NameSortKey.sameName.
                val clashingName = next.values.any { it.name == row.name && it.id != row.id }
                if (!next.containsKey(row.id) && !clashingName) next[row.id] = row
            }
            categoryRows.value = next
        }

        override suspend fun insertCategory(category: ExpenseCategoryEntity) {
            val current = categoryRows.value
            check(!current.containsKey(category.id)) { "category ${category.id} already exists" }
            check(current.values.none { it.name == category.name }) { "category name ${category.name} is taken" }
            categoryRows.value = current + (category.id to category)
        }

        override suspend fun renameCategory(id: String, name: String, sortKey: String) {
            val current = categoryRows.value
            val row = current[id] ?: return
            categoryRows.value = current + (id to row.copy(name = name).apply { this.sortKey = sortKey })
        }

        override suspend fun deleteCategory(id: String) {
            categoryRows.value = categoryRows.value - id
            entryRows.value = entryRows.value.mapValues { (_, entry) ->
                if (entry.categoryId == id) entry.copy(categoryId = null) else entry
            }
        }

        override fun observeBetween(from: String, to: String): Flow<List<ExpenseEntryEntity>> =
            entryRows.map { rows -> ledgerBetween(rows.values, from, to, newestFirst = true) }

        override suspend fun between(from: String, to: String): List<ExpenseEntryEntity> =
            ledgerBetween(entryRows.value.values, from, to, newestFirst = false)

        override suspend fun entry(id: String): ExpenseEntryEntity? = entryRows.value[id]

        override suspend fun entriesOfDocument(documentId: String): List<ExpenseEntryEntity> =
            entryRows.value.values.filter { it.documentId == documentId }.sortedByDescending { it.occurredOn }

        override suspend fun insertEntry(entry: ExpenseEntryEntity) {
            val current = entryRows.value
            check(!current.containsKey(entry.id)) { "entry ${entry.id} already exists" }
            entryRows.value = current + (entry.id to entry)
        }

        override suspend fun updateEntry(entry: ExpenseEntryEntity): Int {
            val current = entryRows.value
            if (!current.containsKey(entry.id)) return 0
            entryRows.value = current + (entry.id to entry)
            return 1
        }

        override suspend fun deleteEntry(id: String) {
            entryRows.value = entryRows.value - id
        }

        override suspend fun entryCount(): Int = entryRows.value.size
    }

    val warranties: WarrantyDao = object : WarrantyDao {
        override fun observeAll(): Flow<List<WarrantyEntity>> = warrantyRows.map { sortedWarranties(it.values) }

        override suspend fun all(): List<WarrantyEntity> = sortedWarranties(warrantyRows.value.values)

        override suspend fun byId(id: String): WarrantyEntity? = warrantyRows.value[id]

        override suspend fun insert(warranty: WarrantyEntity) {
            val current = warrantyRows.value
            check(!current.containsKey(warranty.id)) { "warranty ${warranty.id} already exists" }
            warrantyRows.value = current + (warranty.id to warranty)
        }

        override suspend fun update(warranty: WarrantyEntity): Int {
            val current = warrantyRows.value
            if (!current.containsKey(warranty.id)) return 0
            warrantyRows.value = current + (warranty.id to warranty)
            return 1
        }

        override suspend fun delete(id: String) {
            warrantyRows.value = warrantyRows.value - id
        }
    }

    val financialReads: FinancialReadDao = object : FinancialReadDao {
        override suspend fun read(documentId: String): FinancialReadEntity? = readRows.value[documentId]

        override fun observeRead(documentId: String): Flow<FinancialReadEntity?> = readRows.map { it[documentId] }

        override suspend fun upsert(read: FinancialReadEntity) {
            readRows.value = readRows.value + (read.documentId to read)
        }

        override suspend fun delete(documentId: String) {
            readRows.value = readRows.value - documentId
        }
    }

    /** The categories the way the query sorts them: by sort order, then by name without regard to case. */
    private fun sortedCategories(rows: Collection<ExpenseCategoryEntity>): List<ExpenseCategoryEntity> =
        rows.sortedWith(compareBy<ExpenseCategoryEntity> { it.sortOrder }.thenBy { it.sortKey }.thenBy { it.name }.thenBy { it.id })

    private fun ledgerBetween(
        rows: Collection<ExpenseEntryEntity>,
        from: String,
        to: String,
        newestFirst: Boolean,
    ): List<ExpenseEntryEntity> {
        val inRange = rows.filter { it.occurredOn >= from && it.occurredOn <= to }
        return if (newestFirst) {
            inRange.sortedWith(compareByDescending<ExpenseEntryEntity> { it.occurredOn }.thenByDescending { it.createdAt })
        } else {
            inRange.sortedWith(compareBy<ExpenseEntryEntity> { it.occurredOn }.thenBy { it.createdAt })
        }
    }

    private fun sortedWarranties(rows: Collection<WarrantyEntity>): List<WarrantyEntity> =
        rows.sortedWith(compareByDescending<WarrantyEntity> { it.purchasedOn }.thenByDescending { it.createdAt })
}
