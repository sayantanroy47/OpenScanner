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
 * Schema 9 to 10 (M2 phase 2.1): the folder, tag and join tables arrive, `document.folderId` arrives empty, and every existing
 * document survives unchanged. Device lane: it runs on the SQLite the app ships, and Room validates the result against `10.json`.
 */
class MigrationOrganizeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("organize-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = listOf(Migration6To7()),
    )

    @Test
    fun migrate10To11KeepsEveryDocumentAndAddsTheOrganisingTables() = runTest {
        val before = helper.createDatabase(10)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 1, 'SAGE', 'document', 'IDLE', 1, 2, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(11, listOf(MIGRATION_10_11))

        after.prepare("SELECT title, pinned, color, folderId FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
            assertEquals(1L, row.getLong(1))
            assertEquals("SAGE", row.getText(2))
            assertEquals(true, row.isNull(3))
        }
        after.prepare("SELECT COUNT(*) FROM folder").use { count ->
            count.step()
            assertEquals(0L, count.getLong(0))
        }
        after.prepare("SELECT COUNT(*) FROM tag").use { count ->
            count.step()
            assertEquals(0L, count.getLong(0))
        }
    }
}
