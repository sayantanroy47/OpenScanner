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
 * Schema 25 to 26 (Milestone R, R.2): the generic Trash's `trash_item` table arrives, and the documents and profiles already there
 * come through untouched. A row needs no document: a page in Trash outlives a document deleted forever, so its handler can still
 * remove its files.
 *
 * Device lane, like [MigrationProfilesTest]. Not run in the phase's environment (no emulator).
 */
class MigrationTrashTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-trash-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate25To26CreatesTheTrashTableAndKeepsEveryDocument() = runTest {
        val before = helper.createDatabase(25)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Lease', 'document', NULL, 2, 10, 0, NULL, 'import', 'IDLE', 1, 1, 5, 0)",
        )
        before.execSQL(
            "INSERT INTO destination_profile (name, destinationId, subfolder, format, namingTemplate, compressionPresetId, " +
                "hasPassword, conflict, position, createdAt) VALUES ('Accounts', 'folder', NULL, 'pdf', NULL, NULL, 0, " +
                "'SKIP', 0, 5)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(26, listOf(MIGRATION_25_26))
        after.prepare("SELECT title, trashedAt FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("Lease", row.getText(0))
            assertEquals(5L, row.getLong(1))
        }
        after.prepare("SELECT COUNT(*) FROM destination_profile").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
        // A page of a document that no longer exists: the table has no foreign key, so the row is kept.
        after.execSQL(
            "INSERT INTO trash_item (id, kind, ownerRef, origin, title, payload, sizeBytes, deletedAt) " +
                "VALUES ('x1', 'page', 'p9', 'gone', 'Invoice, page 3', '{}', 2048, 7)",
        )
        after.prepare("SELECT kind, ownerRef, origin, sizeBytes, deletedAt FROM trash_item WHERE id = 'x1'").use { row ->
            assertTrue(row.step())
            assertEquals("page", row.getText(0))
            assertEquals("p9", row.getText(1))
            assertEquals("gone", row.getText(2))
            assertEquals(2048L, row.getLong(3))
            assertEquals(7L, row.getLong(4))
        }
    }

    @Test
    fun theStatementIsWhatRoomExpects() {
        // The one statement, so a change to the entity that forgets the migration is caught next to it.
        assertEquals(listOf(MigrationTrash.CREATE_TRASH_ITEM), MigrationTrash.statements)
        assertTrue(MigrationTrash.CREATE_TRASH_ITEM.contains("PRIMARY KEY(`id`)"))
    }
}
