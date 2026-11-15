// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * Schema 11 to 12 (M6 phase 6.3): the due dates, page fingerprints, reference numbers and document links arrive empty, every
 * existing document survives unchanged, and the cascades that delete a document take its new rows with it.
 *
 * NOT RUN in the implementation phase: it is an instrumented test and needs the device lane. The build pass must generate
 * `schemas/.../16.json` and `17.json` before this can validate.
 */
class MigrationProactiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("proactive-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
    )

    private fun insertDocument(connection: androidx.sqlite.SQLiteConnection, id: String) {
        connection.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('$id', 'SCAN', 'Bill', 'receipt', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 2, NULL, 0)",
        )
    }

    @Test
    fun migrate16To17KeepsEveryDocumentAndAddsTheProactiveTablesEmpty() = runTest {
        val before = helper.createDatabase(16)
        insertDocument(before, "d1")
        before.close()

        val after = helper.runMigrationsAndValidate(17, listOf(MIGRATION_16_17))

        after.prepare("SELECT title FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Bill", row.getText(0))
        }
        listOf("document_due", "document_action", "page_fingerprint", "document_reference", "document_link").forEach { table ->
            after.prepare("SELECT COUNT(*) FROM $table").use { count ->
                count.step()
                assertEquals("$table starts empty", 0L, count.getLong(0))
            }
        }
    }

    @Test
    fun deleting_a_document_takes_its_due_dates_references_and_links_with_it() = runTest {
        val before = helper.createDatabase(16)
        insertDocument(before, "d1")
        insertDocument(before, "d2")
        before.close()

        val after = helper.runMigrationsAndValidate(17, listOf(MIGRATION_16_17))
        after.execSQL(
            "INSERT INTO document_due (documentId, kind, dueDate, literal, pageIndex, confidence, state, reminderAt, " +
                "createdAt, updatedAt) VALUES ('d1', 'DUE', '2026-11-01', '1 Nov 2026', 0, 0.8, 'SUGGESTED', NULL, 1, 1)",
        )
        after.execSQL("INSERT INTO document_reference (documentId, value) VALUES ('d1', 'INV1042')")
        after.execSQL(
            "INSERT INTO document_link (fromDocumentId, toDocumentId, kind, createdAt) VALUES ('d1', 'd2', 'PAYMENT_FOR', 1)",
        )
        after.execSQL("DELETE FROM document WHERE id = 'd1'")

        listOf("document_due", "document_reference", "document_link").forEach { table ->
            after.prepare("SELECT COUNT(*) FROM $table").use { count ->
                count.step()
                assertEquals("$table is cleared with its document", 0L, count.getLong(0))
            }
        }
    }

    @Test
    fun a_due_date_with_the_same_kind_and_date_twice_is_refused() = runTest {
        val before = helper.createDatabase(16)
        insertDocument(before, "d1")
        before.close()
        val after = helper.runMigrationsAndValidate(17, listOf(MIGRATION_16_17))

        val insert = "INSERT INTO document_due (documentId, kind, dueDate, literal, pageIndex, confidence, state, reminderAt, " +
            "createdAt, updatedAt) VALUES ('d1', 'DUE', '2026-11-01', '1 Nov 2026', 0, 0.8, 'SUGGESTED', NULL, 1, 1)"
        after.execSQL(insert)
        val second = runCatching { after.execSQL(insert) }.isSuccess

        assertFalse(second)
    }
}
