// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.model.AutomationCodec
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCodec
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule as JUnitRule

/**
 * Schema 27 to 28 (Milestone R, R.7, D10): the `automation` table arrives, every rule and every recipe is converted into it in the
 * order they ran (rules first, then recipes by name), each keeps its id, a row a newer build wrote is left in its old table, and the
 * old tables keep their rows, unread.
 *
 * Device lane, like [MigrationTrashTest]. Not run in the phase's environment (no emulator); the pure conversion it relies on is tested
 * on the JVM in `core:model` (`AutomationConversionTest`).
 */
class MigrationAutomationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:JUnitRule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-automation-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    private val receipts = Rule(
        id = RuleId("r-receipts"),
        name = "Receipts",
        trigger = RuleTrigger.Captured(SourceMode.RECEIPT),
        condition = RuleCondition.TextContains(terms = "Lidl"),
        actions = listOf(RuleAction.MoveToFolder(FolderId("f")), RuleAction.AddTags(listOf(TagId("t"))), RuleAction.SendTo("drive")),
    )
    private val monthly = Rule(id = RuleId("r-monthly"), name = "Monthly", trigger = RuleTrigger.Scheduled(Cadence.MONTHLY))

    private val recipe =
        """{"schema":"openscanner.recipe","schemaVersion":1,"name":"Archive","steps":[{"type":"compress","params":{"maxDpi":150,"jpegQuality":70}},{"type":"send","params":{"destination":"drive"}}]}"""

    private fun SQLiteConnection.insertRule(id: String, position: Int, enabled: Boolean, definition: String) {
        prepare("INSERT INTO automation_rule (id, position, enabled, name, definition, updatedAt) VALUES (?, ?, ?, ?, ?, 1)").use {
            it.bindText(1, id)
            it.bindLong(2, position.toLong())
            it.bindLong(3, if (enabled) 1L else 0L)
            it.bindText(4, id)
            it.bindText(5, definition)
            it.step()
        }
    }

    private fun SQLiteConnection.insertRecipe(id: String, name: String, definition: String) {
        prepare("INSERT INTO recipe (id, name, definition, createdAt, updatedAt) VALUES (?, ?, ?, 3, 4)").use {
            it.bindText(1, id)
            it.bindText(2, name)
            it.bindText(3, definition)
            it.step()
        }
    }

    @Test
    fun migrate27To28ConvertsEveryRuleAndRecipeInOrder() = runTest {
        val before = helper.createDatabase(27)
        before.insertRule("r-monthly", position = 1, enabled = false, definition = RuleCodec.encodeRule(monthly))
        before.insertRule("r-receipts", position = 0, enabled = true, definition = RuleCodec.encodeRule(receipts))
        before.insertRule("r-future", position = 2, enabled = true, definition = """{"id":"r-future","trigger":{"kind":"fromTheFuture"}}""")
        before.insertRecipe("rec-archive", "Archive", recipe)
        before.close()

        val after = helper.runMigrationsAndValidate(28, listOf(MIGRATION_27_28))

        val rows = mutableListOf<Triple<String, Int, String>>()
        val definitions = mutableMapOf<String, String>()
        after.prepare("SELECT id, position, triggerKind, definition, enabled FROM automation ORDER BY position").use { row ->
            while (row.step()) {
                rows += Triple(row.getText(0), row.getLong(1).toInt(), row.getText(2))
                definitions[row.getText(0)] = row.getText(3)
                if (row.getText(0) == "r-monthly") assertEquals(0L, row.getLong(4))
            }
        }
        assertEquals(
            listOf(Triple("r-receipts", 0, "scanned"), Triple("r-monthly", 1, "scheduled"), Triple("rec-archive", 2, "manual")),
            rows,
        )

        val converted = AutomationCodec.decode(definitions.getValue("r-receipts"))!!
        assertEquals(AutomationTrigger.Scanned(SourceMode.RECEIPT), converted.trigger)
        assertEquals(RuleCondition.TextContains(terms = "Lidl"), converted.conditions)
        assertEquals(
            listOf(AutomationStep.MoveToFolder(FolderId("f")), AutomationStep.AddTags(listOf(TagId("t"))), AutomationStep.SendTo("drive")),
            converted.steps,
        )
        val archive = AutomationCodec.decode(definitions.getValue("rec-archive"))!!
        assertEquals(AutomationTrigger.Manual, archive.trigger)
        assertTrue(archive.makesCopies)
        assertEquals(3L, archive.createdAt)

        // The old tables stay, unread, with every row: the one a newer build wrote included.
        after.prepare("SELECT COUNT(*) FROM automation_rule").use { row ->
            assertTrue(row.step())
            assertEquals(3L, row.getLong(0))
        }
        after.prepare("SELECT COUNT(*) FROM recipe").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
        }
    }

    @Test
    fun anEmptyLibraryMigratesToAnEmptyTable() = runTest {
        helper.createDatabase(27).close()

        val after = helper.runMigrationsAndValidate(28, listOf(MIGRATION_27_28))

        after.prepare("SELECT COUNT(*) FROM automation").use { row ->
            assertTrue(row.step())
            assertEquals(0L, row.getLong(0))
        }
        after.execSQL("INSERT INTO automation VALUES ('a', 0, 1, 'n', 'manual', '{}', 0, 0)")
    }

    @Test
    fun theStatementsAreWhatRoomExpects() {
        assertEquals(
            listOf(MigrationAutomation.CREATE_AUTOMATION, MigrationAutomation.INDEX_AUTOMATION_POSITION),
            MigrationAutomation.statements,
        )
        assertFalse(MigrationAutomation.CREATE_AUTOMATION.contains("`trigger`"))
    }
}
