// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.model.NameSortKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Schema 28 to 29 (the 2026-10-29 review): the PDF copy link, the import hash, the export size, the sort keys and the upload queue's
 * foreign key. Every document and every named row comes through with its sort key filled, a queue row whose document is gone is left
 * out, the others keep their ids and the job counter is not wound back, and the two new foreign keys act.
 *
 * Device lane, like [MigrationFirstLineTest]. Not run in the phase's environment (no emulator).
 */
class MigrationSchema29Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-schema-29-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    private fun SQLiteConnection.insertDocument(id: String, title: String) {
        prepare(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES (?, 'SCAN', ?, 'document', NULL, 1, 10, 0, NULL, 'document', 'DONE', 1, 1, NULL, 0)",
        ).use {
            it.bindText(1, id)
            it.bindText(2, title)
            it.step()
        }
    }

    private fun SQLiteConnection.insertJob(id: Long, documentId: String, destination: String) {
        execSQL(
            "INSERT INTO upload_job (id, documentId, destinationId, contentHash, displayName, state, inboxRemove, attempts, " +
                "bytesDone, bytesTotal, createdAt, updatedAt) " +
                "VALUES ($id, '$documentId', '$destination', 'h', 'Lease.pdf', 'QUEUED', 0, 0, 0, 0, 1, 1)",
        )
    }

    private fun SQLiteConnection.text(sql: String): String? = prepare(sql).use { row ->
        if (row.step() && !row.isNull(0)) row.getText(0) else null
    }

    private fun SQLiteConnection.long(sql: String): Long? = prepare(sql).use { row ->
        if (row.step() && !row.isNull(0)) row.getLong(0) else null
    }

    @Test
    fun migrate28To29KeepsEveryRowFillsTheKeysAndDropsOnlyOrphanSends() = runTest {
        val before = helper.createDatabase(28)
        // A library of a few thousand documents: the backfill must get through it in one migration.
        repeat(2_000) { before.insertDocument("bulk-$it", "Scan $it") }
        before.insertDocument("d-eclair", "Éclair")
        before.insertDocument("d-zebra", "Zebra")
        before.execSQL(
            "INSERT INTO folder (id, parentId, name, color, sortOrder, createdAt, updatedAt) VALUES ('f', NULL, 'Ärzte', NULL, 0, 1, 1)",
        )
        before.execSQL("INSERT INTO tag (id, name, createdAt) VALUES ('t', 'Café', 1)")
        before.execSQL("INSERT INTO expense_category (id, builtInKey, name, sortOrder, createdAt) VALUES ('c', NULL, 'Straße', 0, 1)")
        before.execSQL("INSERT INTO person (id, kind, name, createdAt, updatedAt) VALUES ('p', 'PERSON', 'Øyvind', 1, 1)")
        before.execSQL("INSERT INTO kit (id, name, template, sizeCapBytes, createdAt, updatedAt) VALUES ('k', 'Visa 2', NULL, NULL, 1, 1)")
        before.execSQL(
            "INSERT INTO correspondent (id, matchKey, name, taxId, iban, logoHash, createdAt) VALUES ('r', 'edf', 'ÉDF', NULL, NULL, NULL, 1)",
        )
        before.execSQL(
            "INSERT INTO custom_field_def (id, docType, name, kind, choices, sortOrder, createdAt) " +
                "VALUES ('x', 'receipt', 'Número', 'TEXT', '', 0, 1)",
        )
        before.insertJob(id = 5, documentId = "d-eclair", destination = "drive")
        before.insertJob(id = 9, documentId = "gone", destination = "drive")
        before.close()

        val after = helper.runMigrationsAndValidate(29, listOf(MIGRATION_28_29))

        assertEquals(2_002L, after.long("SELECT COUNT(*) FROM document"))
        assertEquals("eclair", after.text("SELECT sortTitle FROM document WHERE id = 'd-eclair'"))
        assertEquals(NameSortKey.of("Scan 1999"), after.text("SELECT sortTitle FROM document WHERE id = 'bulk-1999'"))
        assertEquals(0L, after.long("SELECT COUNT(*) FROM document WHERE sortTitle = ''"))
        // The new columns start empty.
        assertEquals(
            0L,
            after.long(
                "SELECT COUNT(*) FROM document WHERE pdfCopyOf IS NOT NULL OR pdfCopySourceAt IS NOT NULL " +
                    "OR contentSha256 IS NOT NULL OR exportSizeBytes IS NOT NULL",
            ),
        )
        assertEquals(NameSortKey.of("Ärzte"), after.text("SELECT sortKey FROM folder WHERE id = 'f'"))
        assertEquals("cafe", after.text("SELECT sortKey FROM tag WHERE id = 't'"))
        assertEquals("strasse", after.text("SELECT sortKey FROM expense_category WHERE id = 'c'"))
        assertEquals("oyvind", after.text("SELECT sortKey FROM person WHERE id = 'p'"))
        assertEquals(NameSortKey.of("Visa 2"), after.text("SELECT sortKey FROM kit WHERE id = 'k'"))
        assertEquals("edf", after.text("SELECT sortKey FROM correspondent WHERE id = 'r'"))
        assertEquals("numero", after.text("SELECT sortKey FROM custom_field_def WHERE id = 'x'"))
        // Name order is now the order a person reads: Éclair before Zebra.
        assertEquals(
            "d-eclair",
            after.text("SELECT id FROM document WHERE id IN ('d-eclair', 'd-zebra') ORDER BY sortTitle LIMIT 1"),
        )

        // The send of a live document kept its id; the one whose document is gone was left behind.
        assertEquals(1L, after.long("SELECT COUNT(*) FROM upload_job"))
        assertEquals("d-eclair", after.text("SELECT documentId FROM upload_job WHERE id = 5"))
        // The counter was at 9: the next job is 10, never a reused 6 to 9.
        assertEquals(9L, after.long("SELECT seq FROM sqlite_sequence WHERE name = 'upload_job'"))
    }

    @Test
    fun theNewForeignKeysActAfterTheMigration() = runTest {
        val before = helper.createDatabase(28)
        before.insertDocument("scan", "Lease")
        before.insertDocument("copy", "Lease (PDF)")
        before.insertJob(id = 1, documentId = "scan", destination = "drive")
        before.close()

        val after = helper.runMigrationsAndValidate(29, listOf(MIGRATION_28_29))
        after.execSQL("PRAGMA foreign_keys = ON")
        after.execSQL("UPDATE document SET pdfCopyOf = 'scan', pdfCopySourceAt = 1 WHERE id = 'copy'")
        after.execSQL("DELETE FROM document WHERE id = 'scan'")

        // The copy stays, unlinked; the scan's send went with it.
        assertTrue(after.long("SELECT COUNT(*) FROM document WHERE id = 'copy'") == 1L)
        assertEquals(null, after.text("SELECT pdfCopyOf FROM document WHERE id = 'copy'"))
        assertEquals(0L, after.long("SELECT COUNT(*) FROM upload_job"))
        // A send for a document that does not exist is refused at the storage layer.
        val refused = runCatching { after.insertJob(id = 2, documentId = "nothing", destination = "drive") }.isFailure
        assertTrue(refused)
        assertFalse(after.long("SELECT COUNT(*) FROM upload_job WHERE id = 2") == 1L)
    }

    @Test
    fun theStatementsAreWhatRoomExpects() {
        assertEquals(7, MigrationSchema29.documentStatements.size)
        assertEquals(
            listOf("folder", "tag", "expense_category", "person", "kit", "correspondent", "custom_field_def"),
            MigrationSchema29.NAMED_TABLES,
        )
        assertTrue(MigrationSchema29.ADD_PDF_COPY_OF.contains("ON DELETE SET NULL"))
        assertTrue(MigrationSchema29.CREATE_UPLOAD_JOB_NEW.contains("ON DELETE CASCADE"))
    }
}
