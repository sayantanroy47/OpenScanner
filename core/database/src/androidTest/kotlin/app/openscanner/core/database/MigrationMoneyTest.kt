// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Schema 19 to 20 (M2 phase 6.2): the expense categories and entries, the warranties and the financial reads arrive, empty, and every existing
 * document survives unchanged. Device lane: written, not run in this phase; Room validates the result against the exported `20.json`.
 */
class MigrationMoneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("money-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
    )

    @Test
    fun migrate19To20KeepsEveryDocumentAndAddsTheMoneyTables() = runTest {
        val before = helper.createDatabase(19)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Receipt', 'receipt', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 2, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(20, listOf(MIGRATION_19_20))

        after.prepare("SELECT title FROM document WHERE id = 'd1'").use { row ->
            row.step()
            assertEquals("Receipt", row.getText(0))
        }
        listOf("expense_category", "expense_entry", "warranty", "financial_read").forEach { table ->
            after.prepare("SELECT COUNT(*) FROM $table").use { count ->
                count.step()
                assertEquals("$table starts empty", 0L, count.getLong(0))
            }
        }
    }
}
