// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/**
 * Schema 13 to 14, the automation rules and their log (phase 6.5, FR-WFL-001), on the device's SQLite as [MigrationSendTest] is.
 *
 * Not run in this environment. It needs `schemas/.../14.json`, which the first Gradle build writes.
 */
class MigrationRulesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("rules-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = listOf(Migration6To7()),
    )

    private fun insertLog(database: androidx.sqlite.SQLiteConnection, ruleId: String, documentId: String, eventKey: String) {
        database.execSQL(
            "INSERT INTO rule_log (ruleId, ruleName, documentId, documentTitle, eventKey, status, at, changes, planned) " +
                "VALUES ('$ruleId', 'Receipts', '$documentId', 'Scan', '$eventKey', 'APPLIED', 1, '[]', '[]')",
        )
    }

    @Test
    fun migrate14To15CreatesTheRuleTablesEmpty() = runTest {
        helper.createDatabase(14).close()
        val after = helper.runMigrationsAndValidate(15, listOf(MIGRATION_14_15))
        after.prepare("SELECT COUNT(*) FROM automation_rule").use { row ->
            row.step()
            assertEquals(0L, row.getLong(0))
        }
        after.prepare("SELECT COUNT(*) FROM rule_log").use { row ->
            row.step()
            assertEquals(0L, row.getLong(0))
        }
    }

    @Test
    fun migrate14To15RefusesASecondLogEntryForTheSameRuleDocumentAndEvent() = runTest {
        helper.createDatabase(14).close()
        val after = helper.runMigrationsAndValidate(15, listOf(MIGRATION_14_15))
        insertLog(after, ruleId = "r-1", documentId = "d-1", eventKey = "finished:1")
        try {
            insertLog(after, ruleId = "r-1", documentId = "d-1", eventKey = "finished:1")
            fail("the unique index must refuse a second log entry for one rule, document and event")
        } catch (expected: Exception) {
            // The rule acts once per event: the database itself refuses the repeat.
        }
    }
}
