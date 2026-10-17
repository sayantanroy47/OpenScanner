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
 * Schema 13 to 14 (M3 3.2): `pdf_reading_state` and `external_pdf` arrive, and the rows already there come through untouched.
 *
 * Device lane, like [MigrationPdfDocumentsTest]: it runs on the SQLite the app ships. Written in this phase, not run: the emulator
 * lane runs it, and the schema JSON for 14 is written by the build that compiles the database.
 */
class MigrationReadingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-reading-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate13To14CreatesTheReadingTablesAndKeepsEveryDocumentAndViewState() = runTest {
        val before = helper.createDatabase(13)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Contract', 'document', NULL, 3, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.execSQL("INSERT INTO pdf_view_state (documentId, viewMode, updatedAt) VALUES ('d1', 'SPREAD', 5)")
        before.close()

        val after = helper.runMigrationsAndValidate(14, listOf(MIGRATION_13_14))

        after.prepare("SELECT viewMode FROM pdf_view_state WHERE documentId = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("SPREAD", row.getText(0))
        }
        after.execSQL(
            "INSERT INTO pdf_reading_state (documentId, theme, pageIndex, pageFraction, zoom, keepAwake, updatedAt) " +
                "VALUES ('d1', 'NIGHT', 4, 0.25, 1.5, 1, 9)",
        )
        after.prepare("SELECT theme, pageIndex, zoom, keepAwake FROM pdf_reading_state WHERE documentId = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("NIGHT", row.getText(0))
            assertEquals(4L, row.getLong(1))
            assertEquals(1.5, row.getDouble(2), 0.0001)
            assertEquals(1L, row.getLong(3))
        }
        after.execSQL(
            "INSERT INTO external_pdf (uri, displayName, lastOpened, readPersisted) VALUES ('content://mail/1', 'Lease.pdf', 7, 1)",
        )
        after.prepare("SELECT displayName, readPersisted FROM external_pdf WHERE uri = 'content://mail/1'").use { row ->
            assertTrue(row.step())
            assertEquals("Lease.pdf", row.getText(0))
            assertEquals(1L, row.getLong(1))
        }
    }

    @Test
    fun deleting_a_document_takes_its_reading_state_with_it() = runTest {
        val before = helper.createDatabase(13)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d2', 'PDF', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()
        val after = helper.runMigrationsAndValidate(14, listOf(MIGRATION_13_14))
        after.execSQL(
            "INSERT INTO pdf_reading_state (documentId, theme, pageIndex, pageFraction, zoom, keepAwake, updatedAt) " +
                "VALUES ('d2', 'SEPIA', 0, 0.0, 1.0, 0, 1)",
        )

        // Foreign keys are off on a raw connection until they are switched on, and the cascade is what is being checked.
        after.execSQL("PRAGMA foreign_keys = ON")
        after.execSQL("DELETE FROM document WHERE id = 'd2'")

        after.prepare("SELECT COUNT(*) FROM pdf_reading_state WHERE documentId = 'd2'").use { row ->
            assertTrue(row.step())
            assertEquals(0L, row.getLong(0))
        }
    }
}
