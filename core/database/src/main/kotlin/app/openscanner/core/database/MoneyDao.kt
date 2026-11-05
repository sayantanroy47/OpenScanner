// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

/**
 * The expense ledger's categories and entries (M2 6.2-03, FR-AI-012).
 *
 * Written by `ExpenseRepository`, which keeps the built-in categories present and checks names before it writes. Dates are ISO text,
 * so a range is a comparison of strings.
 */
@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expense_category ORDER BY sortOrder ASC, sortKey ASC, name ASC, id ASC")
    fun observeCategories(): Flow<List<ExpenseCategoryEntity>>

    @Query("SELECT * FROM expense_category ORDER BY sortOrder ASC, sortKey ASC, name ASC, id ASC")
    suspend fun categories(): List<ExpenseCategoryEntity>

    @Query("SELECT * FROM expense_category WHERE id = :id")
    suspend fun category(id: String): ExpenseCategoryEntity?

    /**
     * The categories whose name has this sort key (schema 29): the candidates for "a category with this name". The repository picks
     * the one whose name is the same to a person (`NameSortKey.sameName`), so a second `Travel` or `Café` is refused rather than filed
     * twice.
     */
    @Query("SELECT * FROM expense_category WHERE sortKey = :sortKey ORDER BY name ASC, id ASC")
    suspend fun categoriesWithSortKey(sortKey: String): List<ExpenseCategoryEntity>

    /** Adds the categories whose ids are not there yet; a built-in category that exists is left as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun seedCategories(categories: List<ExpenseCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: ExpenseCategoryEntity)

    /** Renames a category; [sortKey] is `NameSortKey.of(name)`, written with it (schema 29). */
    @Query("UPDATE expense_category SET name = :name, sortKey = :sortKey WHERE id = :id")
    suspend fun renameCategory(id: String, name: String, sortKey: String)

    /** Removes a category; its entries stay, with no category (the foreign key clears them). */
    @Query("DELETE FROM expense_category WHERE id = :id")
    suspend fun deleteCategory(id: String)

    /** The entries whose date is from [from] to [to], both inclusive, newest first: the ledger's list. */
    @Query(
        """
        SELECT * FROM expense_entry
        WHERE occurredOn BETWEEN :from AND :to
        ORDER BY occurredOn DESC, createdAt DESC
        """,
    )
    fun observeBetween(from: String, to: String): Flow<List<ExpenseEntryEntity>>

    /** The same entries oldest first, for the report, which reads them once. */
    @Query(
        """
        SELECT * FROM expense_entry
        WHERE occurredOn BETWEEN :from AND :to
        ORDER BY occurredOn ASC, createdAt ASC
        """,
    )
    suspend fun between(from: String, to: String): List<ExpenseEntryEntity>

    @Query("SELECT * FROM expense_entry WHERE id = :id")
    suspend fun entry(id: String): ExpenseEntryEntity?

    @Query("SELECT * FROM expense_entry WHERE documentId = :documentId ORDER BY occurredOn DESC")
    suspend fun entriesOfDocument(documentId: String): List<ExpenseEntryEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntry(entry: ExpenseEntryEntity)

    @Update
    suspend fun updateEntry(entry: ExpenseEntryEntity): Int

    @Query("DELETE FROM expense_entry WHERE id = :id")
    suspend fun deleteEntry(id: String)

    @Query("SELECT COUNT(*) FROM expense_entry")
    suspend fun entryCount(): Int
}

/** Warranties (M2 6.2-05, FR-AI-013). Written by `WarrantyRepository`. */
@Dao
interface WarrantyDao {
    /** Newest purchase first, so a fresh product is at the top of the list. */
    @Query("SELECT * FROM warranty ORDER BY purchasedOn DESC, createdAt DESC")
    fun observeAll(): Flow<List<WarrantyEntity>>

    @Query("SELECT * FROM warranty ORDER BY purchasedOn DESC, createdAt DESC")
    suspend fun all(): List<WarrantyEntity>

    @Query("SELECT * FROM warranty WHERE id = :id")
    suspend fun byId(id: String): WarrantyEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(warranty: WarrantyEntity)

    @Update
    suspend fun update(warranty: WarrantyEntity): Int

    @Query("DELETE FROM warranty WHERE id = :id")
    suspend fun delete(id: String)
}

/** What was read from each document's financial paper (M2 6.2-01). Written by `FinancialReadRepository`. */
@Dao
interface FinancialReadDao {
    @Query("SELECT * FROM financial_read WHERE documentId = :documentId")
    suspend fun read(documentId: String): FinancialReadEntity?

    @Query("SELECT * FROM financial_read WHERE documentId = :documentId")
    fun observeRead(documentId: String): Flow<FinancialReadEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(read: FinancialReadEntity)

    @Query("DELETE FROM financial_read WHERE documentId = :documentId")
    suspend fun delete(documentId: String)
}
