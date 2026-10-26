// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationCodec
import app.openscanner.core.model.AutomationConversion

/**
 * Schema 27 to 28 (Milestone R, phase R.7, decision D10): one `automation` table, filled from the rules and the recipes.
 *
 * The table and its index are what Room generates for [AutomationEntity], so Room's validation finds exactly what it expects.
 * Then every rule (`automation_rule`, in the order they run) and every recipe (`recipe`, by name, after the rules) is converted
 * with `AutomationConversion` and written as one row, keeping its id: the rule log names rules by id, and Trash rows and the
 * recipe runs keep finding what they name. A row this build cannot read (a rule or recipe a newer build wrote) is not converted;
 * it stays in its old table, which is left in place and unread for one release, so nothing is lost and a downgrade finds it.
 */
object MigrationAutomation {
    const val CREATE_AUTOMATION: String =
        "CREATE TABLE IF NOT EXISTS `automation` (`id` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
            "`enabled` INTEGER NOT NULL, `name` TEXT NOT NULL, `triggerKind` TEXT NOT NULL, `definition` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    const val INDEX_AUTOMATION_POSITION: String =
        "CREATE INDEX IF NOT EXISTS `index_automation_position` ON `automation` (`position`)"

    val statements: List<String> = listOf(CREATE_AUTOMATION, INDEX_AUTOMATION_POSITION)

    /** A row of an old table as the conversion reads it. */
    data class OldRule(val id: String, val position: Int, val enabled: Boolean, val definition: String)

    data class OldRecipe(val id: String, val definition: String, val createdAt: Long, val updatedAt: Long)

    /** A row of the new table as it is written. */
    data class NewRow(
        val id: String,
        val position: Int,
        val enabled: Boolean,
        val name: String,
        val triggerKind: String,
        val definition: String,
        val createdAt: Long,
        val updatedAt: Long,
    )

    /**
     * The new rows for [rules] and [recipes]: the rules first, in their order, then the recipes in the order given. A rule's switch
     * is its row's (the list wrote both). Pure, so it is tested on the JVM with fixtures of every kind.
     */
    fun convert(rules: List<OldRule>, recipes: List<OldRecipe>): List<NewRow> {
        val rows = mutableListOf<NewRow>()
        rules.sortedWith(compareBy({ it.position }, { it.id })).forEach { old ->
            val automation = AutomationConversion.fromRuleJson(old.definition)?.copy(enabled = old.enabled) ?: return@forEach
            rows += rowOf(automation, position = rows.size)
        }
        recipes.forEach { old ->
            val automation = AutomationConversion.fromRecipeJson(old.id, old.definition, old.createdAt, old.updatedAt)
                ?: return@forEach
            rows += rowOf(automation, position = rows.size)
        }
        return rows
    }

    private fun rowOf(automation: Automation, position: Int): NewRow = NewRow(
        id = automation.id.value,
        position = position,
        enabled = automation.enabled,
        name = automation.name,
        triggerKind = AutomationCodec.triggerKind(automation.trigger),
        definition = AutomationCodec.encode(automation),
        createdAt = automation.createdAt,
        updatedAt = automation.updatedAt,
    )

    const val SELECT_RULES: String = "SELECT id, position, enabled, definition FROM automation_rule"
    const val SELECT_RECIPES: String = "SELECT id, definition, createdAt, updatedAt FROM recipe ORDER BY name, id"
    const val INSERT_AUTOMATION: String =
        "INSERT OR IGNORE INTO automation (id, position, enabled, name, triggerKind, definition, createdAt, updatedAt) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
}

/** The migration from schema 27 to 28. Registered in `DatabaseFactory`. */
object MIGRATION_27_28 : Migration(27, 28) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationAutomation.statements.forEach { connection.execSQL(it) }
        val rules = mutableListOf<MigrationAutomation.OldRule>()
        connection.prepare(MigrationAutomation.SELECT_RULES).use { row ->
            while (row.step()) {
                rules += MigrationAutomation.OldRule(
                    id = row.getText(0),
                    position = row.getLong(1).toInt(),
                    enabled = row.getLong(2) != 0L,
                    definition = row.getText(3),
                )
            }
        }
        val recipes = mutableListOf<MigrationAutomation.OldRecipe>()
        connection.prepare(MigrationAutomation.SELECT_RECIPES).use { row ->
            while (row.step()) {
                recipes += MigrationAutomation.OldRecipe(
                    id = row.getText(0),
                    definition = row.getText(1),
                    createdAt = row.getLong(2),
                    updatedAt = row.getLong(3),
                )
            }
        }
        MigrationAutomation.convert(rules, recipes).forEach { new ->
            connection.prepare(MigrationAutomation.INSERT_AUTOMATION).use { insert ->
                insert.bindText(1, new.id)
                insert.bindLong(2, new.position.toLong())
                insert.bindLong(3, if (new.enabled) 1L else 0L)
                insert.bindText(4, new.name)
                insert.bindText(5, new.triggerKind)
                insert.bindText(6, new.definition)
                insert.bindLong(7, new.createdAt)
                insert.bindLong(8, new.updatedAt)
                insert.step()
            }
        }
    }
}
