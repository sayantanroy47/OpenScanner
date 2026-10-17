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
 * Schema 18 to 19 (M4 4.4): `pdf_view_state` gains `trimMargins`, off for every row already there, and the rows come through
 * untouched. Device lane: written, not run in this phase's environment. It needs the schema JSON for 18 and 19, which the build
 * writes; 18 is the schema the phase that owns 17 to 18 produces.
 */
class MigrationViewerProTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-viewer-pro-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate18To19AddsTheTrimFlagOffForExistingViewStates() = runTest {
        val before = helper.createDatabase(18)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Contract', 'document', NULL, 3, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.execSQL(
            "INSERT INTO pdf_view_state (documentId, viewMode, updatedAt) VALUES ('d1', 'SPREAD', 5)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(19, listOf(MIGRATION_18_19))

        after.prepare("SELECT viewMode, trimMargins FROM pdf_view_state WHERE documentId = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("SPREAD", row.getText(0))
            assertEquals(0L, row.getLong(1))
        }
        after.prepare("SELECT kind, pageCount FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("PDF", row.getText(0))
            assertEquals(3L, row.getLong(1))
        }
    }

    @Test
    fun after_the_migration_a_trim_flag_can_be_set_and_read_back() = runTest {
        val before = helper.createDatabase(18)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d2', 'PDF', 'Invoice', 'document', NULL, 1, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(19, listOf(MIGRATION_18_19))
        after.execSQL("INSERT INTO pdf_view_state (documentId, viewMode, updatedAt, trimMargins) VALUES ('d2', 'DEFAULT', 6, 1)")

        after.prepare("SELECT trimMargins FROM pdf_view_state WHERE documentId = 'd2'").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
    }
}
