// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/**
 * Schema 29 to 30 (A14-X, A9e-022, A8-010): the stored subtitles and the zero letterhead hashes are cleared, and the page gets its
 * nullable capture-time column with no value filled in. The
 * subtitle clear moved here from 28 to 29, so a device already on 29 gets it. A correspondent with a real hash keeps it.
 *
 * Device lane, like [MigrationSchema29Test]. Not run in the phase's environment (no emulator).
 */
class MigrationSchema30Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-schema-30-${System.nanoTime()}.db"),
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

    private fun SQLiteConnection.insertCorrespondent(id: String, logoHash: Long?) {
        prepare(
            "INSERT INTO correspondent (id, matchKey, name, taxId, iban, logoHash, createdAt) VALUES (?, ?, ?, NULL, NULL, ?, 1)",
        ).use {
            it.bindText(1, id)
            it.bindText(2, id)
            it.bindText(3, id)
            if (logoHash == null) it.bindNull(4) else it.bindLong(4, logoHash)
            it.step()
        }
    }

    private fun SQLiteConnection.text(sql: String): String? = prepare(sql).use { row ->
        if (row.step() && !row.isNull(0)) row.getText(0) else null
    }

    private fun SQLiteConnection.long(sql: String): Long? = prepare(sql).use { row ->
        if (row.step() && !row.isNull(0)) row.getLong(0) else null
    }

    @Test
    fun migrate29To30ClearsStoredSubtitlesAndZeroLogoHashesAndKeepsEverythingElse() = runTest {
        val before = helper.createDatabase(29)
        before.insertDocument("titled", "Lease")
        before.insertDocument("untitled", "Receipt")
        before.execSQL("UPDATE document SET first_line = 'tha Kaa Amaha fuion' WHERE id = 'titled'")
        before.insertCorrespondent("blank", logoHash = 0L)
        before.insertCorrespondent("real", logoHash = 1_234_567_890_123L)
        before.insertCorrespondent("none", logoHash = null)
        before.execSQL(
            "INSERT INTO page (id, documentId, pageIndex, originalPath, recipeJson, recipeVersion, " +
                "engineVersion, width, height, originalHash) " +
                "VALUES ('pg', 'titled', 0, '/docs/titled/pages/pg/original.jpg', '{}', 1, 'CAPTURE_ONLY', 0, 0, 'hash')",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(30, listOf(MIGRATION_29_30))

        // Every subtitle is cleared, so the backfill works it out again; the documents themselves stay.
        assertEquals(2L, after.long("SELECT COUNT(*) FROM document"))
        assertNull(after.text("SELECT first_line FROM document WHERE id = 'titled'"))
        assertNull(after.text("SELECT first_line FROM document WHERE id = 'untitled'"))
        assertEquals("Lease", after.text("SELECT title FROM document WHERE id = 'titled'"))
        // A stored zero (a blank letterhead) is no hash: it matches nothing and a real letterhead can be attached.
        assertNull(after.long("SELECT logoHash FROM correspondent WHERE id = 'blank'"))
        // A real hash is kept as it was, and so is a correspondent with none.
        assertEquals(1_234_567_890_123L, after.long("SELECT logoHash FROM correspondent WHERE id = 'real'"))
        assertNull(after.long("SELECT logoHash FROM correspondent WHERE id = 'none'"))
        assertEquals(3L, after.long("SELECT COUNT(*) FROM correspondent"))
        // The capture time column is added (A8-010). A page made before it has no time, so it stays NULL and the seal uses the file's.
        assertEquals(1L, after.long("SELECT COUNT(*) FROM pragma_table_info('page') WHERE name = 'capturedAt'"))
        assertNull(after.long("SELECT capturedAt FROM page WHERE id = 'pg'"))
    }

    @Test
    fun migrate28To29LeavesSubtitlesForTheStepThatClearsThem() = runTest {
        val before = helper.createDatabase(28)
        before.insertDocument("titled", "Lease")
        before.execSQL("UPDATE document SET first_line = 'Kept line' WHERE id = 'titled'")
        before.close()

        val after = helper.runMigrationsAndValidate(29, listOf(MIGRATION_28_29))

        assertEquals("Kept line", after.text("SELECT first_line FROM document WHERE id = 'titled'"))
    }
}
