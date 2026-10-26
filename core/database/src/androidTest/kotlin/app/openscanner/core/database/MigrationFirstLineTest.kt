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
 * Schema 26 to 27 (Milestone R, R.5): the documents gain `first_line` and `source_app`, both nullable, and every document already in
 * the library comes through untouched with both empty. Nothing is backfilled by SQL: the library reads the page text itself.
 *
 * Device lane, like [MigrationTrashTest]. Not run in the phase's environment (no emulator).
 */
class MigrationFirstLineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-first-line-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate26To27AddsBothColumnsEmptyAndKeepsEveryDocument() = runTest {
        val before = helper.createDatabase(26)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Lease', 'document', NULL, 2, 10, 0, NULL, 'document', 'DONE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(27, listOf(MIGRATION_26_27))
        after.prepare("SELECT title, first_line, source_app FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("Lease", row.getText(0))
            assertTrue(row.isNull(1))
            assertTrue(row.isNull(2))
        }
        // Both columns take text once written, which is how the OCR save and the share-in import fill them.
        after.execSQL("UPDATE document SET first_line = 'Lidl, Oranienstraße 12', source_app = 'Genius Scan' WHERE id = 'd1'")
        after.prepare("SELECT first_line, source_app FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("Lidl, Oranienstraße 12", row.getText(0))
            assertEquals("Genius Scan", row.getText(1))
        }
    }

    @Test
    fun theStatementsAreWhatRoomExpects() {
        // The two statements, in order, so a change to the entity that forgets the migration is caught next to it.
        assertEquals(
            listOf(MigrationFirstLine.ADD_FIRST_LINE, MigrationFirstLine.ADD_SOURCE_APP),
            MigrationFirstLine.statements,
        )
    }
}
