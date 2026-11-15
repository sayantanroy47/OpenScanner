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
 * Schema 9 -> 10 (M1 2.3-02, 2.3-04): every existing document keeps its title and is locked against automatic naming, and the
 * `extracted_field` table arrives with its foreign keys and its one-row-per-field rule.
 *
 * Device lane, like `MigrationTest`: it runs on the SQLite the app ships. It is written here and is not run in this phase's
 * host gate, because that lane needs an emulator or a phone.
 */
class MigrationAutoNamingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("auto-naming-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
    )

    @Test
    fun migrate9To10LocksEveryExistingTitleAndKeepsEveryRow() = runTest {
        val before = helper.createDatabase(9)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb, asn, barcode) " +
                "VALUES ('d1', 'SCAN', 'Scan 14:03', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL, NULL, NULL)",
        )
        before.execSQL(
            "INSERT INTO page (id, documentId, pageIndex, originalPath, recipeJson, recipeVersion, engineVersion, " +
                "renderPath, thumbPath, width, height, originalHash) " +
                "VALUES ('p1', 'd1', 0, '/a.jpg', '{}', 1, 'capture', NULL, NULL, 100, 200, 'h')",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(10, listOf(MIGRATION_9_10))

        after.prepare("SELECT title, titleLocked FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Scan 14:03", row.getText(0))
            assertEquals(1L, row.getLong(1))
        }
    }

    @Test
    fun extractedFieldsHoldOneValuePerFieldAndGoWithTheirDocumentAndPage() = runTest {
        val before = helper.createDatabase(9)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb, asn, barcode) " +
                "VALUES ('d1', 'SCAN', 'Scan', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL, NULL, NULL)",
        )
        before.execSQL(
            "INSERT INTO page (id, documentId, pageIndex, originalPath, recipeJson, recipeVersion, engineVersion, " +
                "renderPath, thumbPath, width, height, originalHash) " +
                "VALUES ('p1', 'd1', 0, '/a.jpg', '{}', 1, 'capture', NULL, NULL, 100, 200, 'h')",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(10, listOf(MIGRATION_9_10))
        after.execSQL("PRAGMA foreign_keys = ON")
        val insert = "INSERT INTO extracted_field (documentId, pageId, field, value, literal, pageIndex, boxLeft, boxTop, " +
            "boxRight, boxBottom, confidence, extractedAt) VALUES ('d1', 'p1', '%s', '%s', '%s', 0, 0.1, 0.2, 0.4, 0.25, 0.9, 5)"
        after.execSQL(insert.format("DATE", "2026-03-14", "14/03/2026"))
        val second = runCatching { after.execSQL(insert.format("DATE", "2026-03-15", "15/03/2026")) }
        assertTrue("a second DATE for the same document must be refused", second.isFailure)

        fun count(sql: String): Long = after.prepare(sql).use { row ->
            row.step()
            row.getLong(0)
        }
        assertEquals(1L, count("SELECT COUNT(*) FROM extracted_field WHERE documentId = 'd1'"))
        after.execSQL("DELETE FROM document WHERE id = 'd1'")
        assertEquals(0L, count("SELECT COUNT(*) FROM extracted_field"))
    }
}
