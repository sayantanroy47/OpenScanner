// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        autoMigrationSpecs = listOf(Migration6To7()),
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
    fun migrate6To7ReplacesTheFts4IndexWithFts5AndKeepsTheDocuments() = runTest {
        val before = helper.createDatabase(6)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL)",
        )
        before.execSQL(
            "INSERT INTO ocr_fts (rowid, pageId, documentId, text, title) " +
                "VALUES (1, 'p1', 'd1', 'old words', 'Letter')",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(7)

        after.prepare("SELECT title FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
        }
        // The old FTS4 table is gone; the new tables and the triggers that feed them are there.
        val names = buildSet {
            after.prepare("SELECT name FROM sqlite_master").use { row -> while (row.step()) add(row.getText(0)) }
        }
        assertFalse(names.contains("ocr_fts"))
        listOf("page_text", "page_text_fts", "page_text_tri", "page_text_after_insert").forEach {
            assertTrue("$it is missing from $names", it in names)
        }
        // A row written to page_text reaches both indexes, and an update and a delete follow.
        after.execSQL(
            "INSERT INTO page_text (pageId, documentId, title, text, updatedAt) " +
                "VALUES ('p1', 'd1', 'Letter', 'invoice 5551234', 5)",
        )
        fun count(sql: String): Long = after.prepare(sql).use { row ->
            row.step()
            row.getLong(0)
        }
        assertEquals(1L, count("SELECT COUNT(*) FROM page_text_fts WHERE page_text_fts MATCH 'invoice'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM page_text_tri WHERE page_text_tri MATCH '\"1234\"'"))
        after.execSQL("UPDATE page_text SET text = 'receipt only' WHERE pageId = 'p1'")
        assertEquals(0L, count("SELECT COUNT(*) FROM page_text_fts WHERE page_text_fts MATCH 'invoice'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM page_text_fts WHERE page_text_fts MATCH 'receipt'"))
        after.execSQL("DELETE FROM page_text WHERE pageId = 'p1'")
        assertEquals(0L, count("SELECT COUNT(*) FROM page_text_fts WHERE page_text_fts MATCH 'receipt'"))
    }

    @Test
    fun migrate8To9KeepsEveryRowAndAddsTheNumberAndTheCodeAsNull() = runTest {
        val before = helper.createDatabase(8)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(9)

        after.prepare("SELECT title, asn, barcode FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
            assertEquals(true, row.isNull(1))
            assertEquals(true, row.isNull(2))
        }
        after.execSQL("UPDATE document SET asn = 123, barcode = 'INV-42' WHERE id = 'd1'")
        after.prepare("SELECT asn, barcode FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals(123L, row.getLong(0))
            assertEquals("INV-42", row.getText(1))
        }
    }

    @Test
    fun migrate7To8KeepsEveryRowAndAddsTheFieldsTableThatGoesWithItsDocument() = runTest {
        val before = helper.createDatabase(7)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, coverThumb) " +
                "VALUES ('d1', 'SCAN', 'Card', 'business_card', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 1, " +
                "NULL, 0, NULL)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(8)

        after.prepare("SELECT title FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Card", row.getText(0))
        }
        after.execSQL("PRAGMA foreign_keys = ON")
        after.execSQL(
            "INSERT INTO document_fields (documentId, kind, json, updatedAt) VALUES ('d1', 'contact', '{}', 3)",
        )
        after.prepare("SELECT kind FROM document_fields WHERE documentId = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("contact", row.getText(0))
        }
        after.execSQL("DELETE FROM document WHERE id = 'd1'")
        after.prepare("SELECT COUNT(*) FROM document_fields").use { row ->
            assertEquals(true, row.step())
            assertEquals(0L, row.getLong(0))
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
    fun migrate13To14KeepsEveryRowAndAddsEmptyChunkAndSmartFolderTables() = runTest {
        val before = helper.createDatabase(13)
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

        val after = helper.runMigrationsAndValidate(14, listOf(MIGRATION_13_14))

        after.prepare("SELECT COUNT(*) FROM document").use { row ->
            assertEquals(true, row.step())
            assertEquals(1L, row.getLong(0))
        }
        after.prepare("SELECT COUNT(*) FROM text_chunk").use { row ->
            assertEquals(true, row.step())
            assertEquals(0L, row.getLong(0))
        }
        after.execSQL(
            "INSERT INTO text_chunk (pageId, documentId, chunkIndex, text, embedding, dim, model, updatedAt) " +
                "VALUES ('p1', 'd1', 0, 'hello', NULL, 0, NULL, 5)",
        )
        after.execSQL(
            "INSERT INTO saved_search (id, name, queryText, createdAt, updatedAt) VALUES ('s1', 'Receipts', 'receipt', 1, 1)",
        )
        after.prepare("SELECT COUNT(*) FROM saved_search").use { row ->
            assertEquals(true, row.step())
            assertEquals(1L, row.getLong(0))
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
