// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Schema 9 to 10 (M3 3.1): the `pdf_view_state` table arrives, and the rows already there come through untouched.
 *
 * Device lane, like [MigrationTest]: it runs on the SQLite the app ships. Not run in this phase's environment (no emulator);
 * it is part of the emulator lane for the phase.
 */
class MigrationPdfDocumentsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-pdf-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate12To13CreatesTheViewStateTableAndKeepsEveryDocument() = runTest {
        val before = helper.createDatabase(12)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Contract', 'document', NULL, 3, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(13, listOf(MIGRATION_12_13))
        after.prepare("SELECT kind, pageCount FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("PDF", row.getText(0))
            assertEquals(3L, row.getLong(1))
        }
        after.execSQL(
            "INSERT INTO pdf_view_state (documentId, viewMode, updatedAt) VALUES ('d1', 'SPREAD', 5)",
        )
        after.prepare("SELECT viewMode FROM pdf_view_state WHERE documentId = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("SPREAD", row.getText(0))
        }
    }
}
