// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The money tables' DAOs against the SQLite the app ships (M2 6.2, schema 20). Device lane only: it is written, not run, in this phase. It checks
 * the statements the in-memory fake only imitates: the unique category name, the foreign keys that clear or cascade, and the inclusive date range.
 */
@RunWith(AndroidJUnit4::class)
class MoneyDaoDeviceTest {
    private lateinit var db: OpenScannerDatabase

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = DatabaseFactory.createInMemory(context)
    }

    @After
    fun close() {
        db.close()
    }

    private suspend fun document(id: String) = db.documentDao().insert(
        DocumentEntity(
            id = id,
            kind = "SCAN",
            title = "Receipt $id",
            docType = "receipt",
            typeConfidence = null,
            pageCount = 1,
            sizeBytes = 10,
            pinned = false,
            color = null,
            sourceMode = "document",
            processingState = "IDLE",
            createdAt = 1L,
            updatedAt = 1L,
            trashedAt = null,
            isDraft = false,
        ),
    )

    private fun category(id: String, name: String, key: String? = null) =
        ExpenseCategoryEntity(id = id, builtInKey = key, name = name, sortOrder = 0, createdAt = 1L)

    private fun entry(id: String, on: String, amount: Long, documentId: String? = null, categoryId: String? = null) =
        ExpenseEntryEntity(
            id = id,
            documentId = documentId,
            vendor = "Vendor $id",
            occurredOn = on,
            amountMinor = amount,
            taxMinor = null,
            currency = "EUR",
            categoryId = categoryId,
            note = "",
            createdAt = 1L,
            updatedAt = 1L,
        )

    @Test
    fun a_category_name_is_unique_by_exact_text_in_the_index() = runTest {
        db.expenseDao().insertCategory(category("c1", "Travel"))

        var refused = false
        try {
            db.expenseDao().insertCategory(category("c2", "Travel"))
        } catch (expected: Exception) {
            refused = true
        }
        assertTrue(refused)
    }

    @Test
    fun a_category_name_differing_only_in_case_is_accepted_by_the_index_and_refused_by_the_repository_check() = runTest {
        db.expenseDao().insertCategory(category("c1", "Travel"))

        // The index is case-sensitive; the repository refuses the case-insensitive clash through the sort key (schema 29).
        db.expenseDao().insertCategory(category("c2", "travel"))
        assertEquals(2, db.expenseDao().categoriesWithSortKey(app.openscanner.core.model.NameSortKey.of("TRAVEL")).size)
    }

    @Test
    fun seeding_the_built_ins_again_adds_nothing_and_keeps_a_renamed_one() = runTest {
        db.expenseDao().seedCategories(listOf(category("builtin-travel", "Travel", key = "travel")))
        db.expenseDao().renameCategory("builtin-travel", "Trips", app.openscanner.core.model.NameSortKey.of("Trips"))

        db.expenseDao().seedCategories(listOf(category("builtin-travel", "Travel", key = "travel")))

        assertEquals("Trips", db.expenseDao().category("builtin-travel")!!.name)
        assertEquals(1, db.expenseDao().categories().size)
    }

    @Test
    fun the_range_is_inclusive_at_both_ends_and_ordered_oldest_first() = runTest {
        db.expenseDao().insertEntry(entry("a", "2026-09-30", 1))
        db.expenseDao().insertEntry(entry("b", "2026-10-01", 2))
        db.expenseDao().insertEntry(entry("c", "2026-10-31", 3))
        db.expenseDao().insertEntry(entry("d", "2026-11-01", 4))

        val rows = db.expenseDao().between("2026-10-01", "2026-10-31")

        assertEquals(listOf("b", "c"), rows.map { it.id })
    }

    @Test
    fun deleting_a_category_clears_the_entries_that_named_it() = runTest {
        db.expenseDao().insertCategory(category("c1", "Parking"))
        db.expenseDao().insertEntry(entry("e1", "2026-10-02", 500, categoryId = "c1"))

        db.expenseDao().deleteCategory("c1")

        assertNull(db.expenseDao().entry("e1")!!.categoryId)
    }

    @Test
    fun deleting_a_receipt_document_keeps_its_entry_with_no_document() = runTest {
        document("doc-1")
        db.expenseDao().insertEntry(entry("e1", "2026-10-02", 500, documentId = "doc-1"))

        db.documentDao().delete("doc-1")

        assertNull(db.expenseDao().entry("e1")!!.documentId)
    }

    @Test
    fun deleting_a_document_clears_the_warranty_link_and_removes_its_financial_read() = runTest {
        document("doc-2")
        db.warrantyDao().insert(
            WarrantyEntity(
                id = "w1",
                product = "Kettle",
                model = "",
                serial = "",
                purchasedOn = "2025-01-15",
                months = 24,
                receiptDocumentId = "doc-2",
                photoDocumentId = null,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        db.financialReadDao().upsert(FinancialReadEntity(documentId = "doc-2", source = "OCR", json = "{}", updatedAt = 1L))

        db.documentDao().delete("doc-2")

        assertNull(db.warrantyDao().byId("w1")!!.receiptDocumentId)
        assertNull(db.financialReadDao().read("doc-2"))
    }

    @Test
    fun a_financial_read_is_replaced_by_the_next_read_of_its_document() = runTest {
        document("doc-3")
        db.financialReadDao().upsert(FinancialReadEntity(documentId = "doc-3", source = "OCR", json = "{\"a\":1}", updatedAt = 1L))
        db.financialReadDao().upsert(FinancialReadEntity(documentId = "doc-3", source = "UPI", json = "{\"a\":2}", updatedAt = 2L))

        assertEquals("{\"a\":2}", db.financialReadDao().read("doc-3")!!.json)
    }

    @Test
    fun an_entry_update_changes_only_the_row_it_names() = runTest {
        db.expenseDao().insertEntry(entry("e1", "2026-10-02", 500))
        db.expenseDao().insertEntry(entry("e2", "2026-10-03", 700))

        db.expenseDao().updateEntry(entry("e1", "2026-10-02", 900))

        assertEquals(900L, db.expenseDao().entry("e1")!!.amountMinor)
        assertEquals(700L, db.expenseDao().entry("e2")!!.amountMinor)
    }
}
