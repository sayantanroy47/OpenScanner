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
 * Schema 17 to 18 (M6 phase 6.1): the suggestion, history, classifier, correspondent and custom-field tables arrive, and
 * `document.correspondentId` arrives empty. Every existing document survives unchanged. Device lane, written and not run in the
 * build pass of this phase: Room validates the result against `18.json`, which the build writes.
 */
class MigrationSuggestionsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("suggestions-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
    )

    @Test
    fun migrate17To18KeepsEveryDocumentAndAddsTheSuggestionTables() = runTest {
        val before = helper.createDatabase(17)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'SCAN', 'Letter', 'document', NULL, 1, 10, 0, NULL, 'document', 'IDLE', 1, 2, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(18, listOf(MIGRATION_17_18))

        after.prepare("SELECT title, correspondentId FROM document WHERE id = 'd1'").use { row ->
            assertEquals(true, row.step())
            assertEquals("Letter", row.getText(0))
            assertEquals(true, row.isNull(1))
        }
        for (table in listOf("suggestion", "ai_change", "classifier_example", "correspondent", "custom_field_def", "custom_field_value")) {
            after.prepare("SELECT COUNT(*) FROM $table").use { count ->
                count.step()
                assertEquals("$table starts empty", 0L, count.getLong(0))
            }
        }
    }

    @Test
    fun theSuggestionTableExistsOnAnEmptyLibraryAfterTheMigration() = runTest {
        helper.createDatabase(17).close()
        val after = helper.runMigrationsAndValidate(18, listOf(MIGRATION_17_18))
        after.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'suggestion'").use { row ->
            row.step()
            assertEquals(1L, row.getLong(0))
        }
    }
}
