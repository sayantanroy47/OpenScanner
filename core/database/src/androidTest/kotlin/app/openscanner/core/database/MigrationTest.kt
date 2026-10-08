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
 * The schema moves from one version to the next without losing a row (docs/database.md section 4).
 *
 * This is the device lane on purpose: the migration runs on the SQLite the app ships, `sqlite-bundled`, which has
 * no host-JVM build. Each test opens the *previous* version's exported schema, writes rows through plain SQL as
 * that version's code would have, runs the migration, and asks Room to validate the result against the new schema.
 */
class MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
    )

    @Test
    fun migrate2To3KeepsEveryRowAndDefaultsTheQualityColumns() = runTest {
        val before = helper.createDatabase(2)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, NULL, 0)",
        )
        before.execSQL(
            "INSERT INTO page (id, documentId, pageIndex, originalPath, recipeJson, recipeVersion, engineVersion, " +
                "renderPath, thumbPath, width, height, originalHash) " +
                "VALUES ('p1', 'd1', 0, '/a.jpg', '{}', 1, 'capture', NULL, NULL, 100, 200, 'h')",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(3)
        after.prepare("SELECT qualityFlags, qualityDismissed, width, height FROM page WHERE id = 'p1'").use { row ->
            assertEquals(true, row.step())
            assertEquals(0L, row.getLong(0))
            assertEquals(0L, row.getLong(1))
            assertEquals(100L, row.getLong(2))
            assertEquals(200L, row.getLong(3))
        }
        after.prepare("SELECT COUNT(*) FROM document").use { count ->
            count.step()
            assertEquals(1L, count.getLong(0))
        }
    }

    @Test
    fun migrate5To6KeepsEveryRowAndAddsAnEmptyEgressLedger() = runTest {
        val before = helper.createDatabase(5)
        before.execSQL(
            "INSERT INTO barcode_scan (id, text, symbology, scannedAt) VALUES ('b1', 'kept', 'QR_CODE', 5)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(6)

        after.prepare("SELECT text FROM barcode_scan WHERE id = 'b1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("kept", row.getText(0))
        }
        after.execSQL(
            "INSERT INTO egress_entry (purpose, destination, outcome, bytesSent, bytesReceived, at, errorKey) " +
                "VALUES ('LANGUAGE_PACK_DOWNLOAD', 'huggingface.co', 'ALLOWED', 120, 8000000, 9, NULL)",
        )
        after.prepare("SELECT COUNT(*), MAX(bytesReceived) FROM egress_entry").use { row ->
            assertEquals(true, row.step())
            assertEquals(1L, row.getLong(0))
            assertEquals(8_000_000L, row.getLong(1))
        }
    }

    @Test
    fun migrate4To5KeepsEveryRowAndAddsAnEmptyBarcodeLog() = runTest {
        val before = helper.createDatabase(4)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(5)

        after.prepare("SELECT title FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
        }
        after.execSQL("INSERT INTO barcode_scan (id, text, symbology, scannedAt) VALUES ('b1', 'hello', 'QR_CODE', 5)")
        after.prepare("SELECT COUNT(*), MAX(text) FROM barcode_scan").use { row ->
            assertEquals(true, row.step())
            assertEquals(1L, row.getLong(0))
            assertEquals("hello", row.getText(1))
        }
    }

    @Test
    fun migrate3To4KeepsEveryRowAndStartsWithoutACover() = runTest {
        val before = helper.createDatabase(3)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(4)

        after.prepare("SELECT title, coverThumb FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
            assertEquals(true, row.isNull(1))
        }
    }
}
