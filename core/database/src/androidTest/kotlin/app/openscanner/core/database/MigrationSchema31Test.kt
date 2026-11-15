// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Schema 30 to 31 (R14c-017): the AI history's `createdAt` index is created, and the rows already there are kept. The helper validates
 * the migrated schema against `schemas/.../31.json`, so an index that differs from the entity's fails here.
 *
 * Device lane, like [MigrationSchema30Test].
 */
class MigrationSchema31Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-schema-31-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    private fun SQLiteConnection.long(sql: String): Long? = prepare(sql).use { row ->
        if (row.step() && !row.isNull(0)) row.getLong(0) else null
    }

    @Test
    fun migrate30To31AddsTheHistoryIndexAndKeepsTheHistory() = runTest {
        val before = helper.createDatabase(30)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d', 'SCAN', 'Lease', 'document', NULL, 1, 10, 0, NULL, 'document', 'DONE', 1, 1, NULL, 0)",
        )
        before.execSQL(
            "INSERT INTO ai_change (id, documentId, kind, source, oldValue, newValue, suggestionId, createdAt, undoneAt) " +
                "VALUES ('c1', 'd', 'TITLE', 'AUTO', 'Scan', 'Lease', NULL, 5, NULL)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(31, listOf(MIGRATION_30_31))

        assertEquals(1L, after.long("SELECT COUNT(*) FROM ai_change"))
        assertEquals(1L, after.long("SELECT COUNT(*) FROM pragma_index_list('ai_change') WHERE name = 'index_ai_change_createdAt'"))
    }
}
