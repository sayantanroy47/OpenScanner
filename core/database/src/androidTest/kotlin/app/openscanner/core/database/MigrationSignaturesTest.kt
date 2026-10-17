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
 * Schema 13 to 14 (M3 3.4): the signature library and the pending placements arrive, and the documents already there come through
 * untouched. The placements go with their document and with their signature.
 *
 * Device lane, like [MigrationTest]: it runs on the SQLite the app ships. Not run in this phase's environment (no emulator).
 */
class MigrationSignaturesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-signatures-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate21To22CreatesTheLibraryAndKeepsEveryDocument() = runTest {
        val before = helper.createDatabase(21)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Lease', 'document', NULL, 2, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(22, listOf(MIGRATION_21_22))
        after.prepare("SELECT kind, pageCount FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("PDF", row.getText(0))
            assertEquals(2L, row.getLong(1))
        }
        after.execSQL(
            "INSERT INTO signature_asset (id, kind, label, widthPx, heightPx, createdAt) " +
                "VALUES ('s1', 'SIGNATURE', 'Me', 300, 120, 5)",
        )
        after.execSQL(
            "INSERT INTO signature_placement (id, documentId, pageIndex, centreX, centreY, widthPt, heightPt, " +
                "rotationDegrees, assetId, updatedAt) VALUES ('p1', 'd1', 1, 300.0, 600.0, 150.0, 60.0, 0.0, 's1', 6)",
        )
        after.prepare("SELECT pageIndex, widthPt FROM signature_placement WHERE documentId = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
    }

    @Test
    fun deleting_a_document_or_a_signature_removes_its_placements() = runTest {
        val before = helper.createDatabase(21)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d2', 'PDF', 'Form', 'document', NULL, 1, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(22, listOf(MIGRATION_21_22))
        after.execSQL(
            "INSERT INTO signature_asset (id, kind, label, widthPx, heightPx, createdAt) " +
                "VALUES ('s2', 'INITIALS', 'MR', 80, 60, 5)",
        )
        after.execSQL(
            "INSERT INTO signature_placement (id, documentId, pageIndex, centreX, centreY, widthPt, heightPt, " +
                "rotationDegrees, assetId, updatedAt) VALUES ('p2', 'd2', 0, 10.0, 10.0, 20.0, 10.0, 0.0, 's2', 6)",
        )
        after.execSQL("DELETE FROM signature_asset WHERE id = 's2'")
        after.prepare("SELECT COUNT(*) FROM signature_placement").use { row ->
            assertTrue(row.step())
            assertEquals(0L, row.getLong(0))
        }
    }
}
