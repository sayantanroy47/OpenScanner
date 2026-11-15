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
 * Schema 11 to 12 (M2 phase 6.6): the notes, links, people, kits and Home tiles arrive empty, `document.sensitive` arrives false on
 * every existing card, and the kit's document link goes null (not the line) when its document is removed.
 *
 * Device lane: it runs on the SQLite the app ships, and Room validates the result against the exported `12.json`.
 */
class MigrationShelvesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("shelves-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate11To12KeepsEveryDocumentAndAddsTheShelfTables() = runTest {
        val before = helper.createDatabase(20)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, folderId) " +
                "VALUES ('card1', 'SCAN', 'Loyalty', 'document', NULL, 1, 10, 0, NULL, 'barcode', 'IDLE', 1, 2, NULL, 0, NULL)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(21, listOf(MIGRATION_20_21))

        after.prepare("SELECT title, sensitive, barcodeFormat FROM document WHERE id = 'card1'").use { row ->
            assertTrue(row.step())
            assertEquals("Loyalty", row.getText(0))
            assertEquals(0L, row.getLong(1))
            assertTrue(row.isNull(2))
        }
        listOf("document_note", "linked_document", "person", "document_person", "kit", "kit_item", "home_tile").forEach { table ->
            after.prepare("SELECT COUNT(*) FROM `$table`").use { count ->
                assertTrue(count.step())
                assertEquals("$table starts empty", 0L, count.getLong(0))
            }
        }
    }

    @Test
    fun removingADocumentLeavesTheKitLineEmptyAndKeepsTheLine() = runTest {
        val before = helper.createDatabase(20)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, folderId) " +
                "VALUES ('d1', 'SCAN', 'Passport', 'passport', NULL, 2, 10, 0, NULL, 'passport', 'IDLE', 1, 2, NULL, 0, NULL)",
        )
        before.close()
        val migrated = helper.runMigrationsAndValidate(21, listOf(MIGRATION_20_21))
        migrated.execSQL("INSERT INTO kit (id, name, template, sizeCapBytes, createdAt, updatedAt) VALUES ('k1', 'Visa', NULL, NULL, 1, 1)")
        migrated.execSQL(
            "INSERT INTO kit_item (id, kitId, label, templateKey, documentId, position, capBytes) " +
                "VALUES ('i1', 'k1', 'Passport', NULL, 'd1', 0, NULL)",
        )
        migrated.execSQL("DELETE FROM document WHERE id = 'd1'")

        migrated.prepare("SELECT COUNT(*), SUM(documentId IS NULL) FROM kit_item WHERE kitId = 'k1'").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
            assertEquals(1L, row.getLong(1))
        }
    }

    @Test
    fun aDeletedNoteStaysInTheTableUntilItIsPurged() = runTest {
        val before = helper.createDatabase(20)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, folderId) " +
                "VALUES ('d3', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 2, NULL, 0, NULL)",
        )
        before.close()
        val migrated = helper.runMigrationsAndValidate(21, listOf(MIGRATION_20_21))
        migrated.execSQL(
            "INSERT INTO document_note (id, documentId, kind, body, audioPath, durationMs, createdAt, updatedAt, deletedAt) " +
                "VALUES ('n1', 'd3', 'TEXT', 'words', NULL, NULL, 1, 1, 50)",
        )

        migrated.prepare("SELECT COUNT(*) FROM document_note WHERE deletedAt IS NOT NULL").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
    }

    @Test
    fun aPersonAssignmentGoesWithItsPersonAndKeepsItsDocument() = runTest {
        val before = helper.createDatabase(20)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft, folderId) " +
                "VALUES ('d2', 'SCAN', 'Car insurance', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 2, NULL, 0, NULL)",
        )
        before.close()
        val migrated = helper.runMigrationsAndValidate(21, listOf(MIGRATION_20_21))
        migrated.execSQL("INSERT INTO person (id, kind, name, createdAt, updatedAt) VALUES ('p1', 'vehicle', 'Car', 1, 1)")
        migrated.execSQL("INSERT INTO document_person (documentId, personId, expiresAt, createdAt) VALUES ('d2', 'p1', 99, 1)")
        migrated.execSQL("DELETE FROM person WHERE id = 'p1'")

        migrated.prepare("SELECT COUNT(*) FROM document WHERE id = 'd2'").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
        migrated.prepare("SELECT COUNT(*) FROM document_person").use { row ->
            assertTrue(row.step())
            assertEquals(0L, row.getLong(0))
        }
    }
}
