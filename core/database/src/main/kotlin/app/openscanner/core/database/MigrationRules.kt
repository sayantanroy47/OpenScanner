// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 13 to 14 (M6 phase 6.5, FR-WFL-001, FR-WFL-002): the rules and the rule log.
 *
 * Two new tables and their indexes; nothing in an existing table changes. Written by hand, as the earlier migrations are,
 * and each statement is what Room generates for [AutomationRuleEntity] and [RuleLogEntity], with the same index names, so Room's
 * validation finds exactly what it expects. The schema JSON for version 14 is exported by the build.
 */
object MigrationRules {
    const val CREATE_AUTOMATION_RULE: String =
        "CREATE TABLE IF NOT EXISTS `automation_rule` (`id` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
            "`enabled` INTEGER NOT NULL, `name` TEXT NOT NULL, `definition` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`))"

    const val INDEX_AUTOMATION_RULE_POSITION: String =
        "CREATE INDEX IF NOT EXISTS `index_automation_rule_position` ON `automation_rule` (`position`)"

    const val CREATE_RULE_LOG: String =
        "CREATE TABLE IF NOT EXISTS `rule_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`ruleId` TEXT NOT NULL, `ruleName` TEXT NOT NULL, `documentId` TEXT NOT NULL, " +
            "`documentTitle` TEXT NOT NULL, `eventKey` TEXT NOT NULL, `status` TEXT NOT NULL, `at` INTEGER NOT NULL, " +
            "`changes` TEXT NOT NULL, `planned` TEXT NOT NULL, `undoneAt` INTEGER)"

    const val INDEX_RULE_LOG_EVENT: String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_rule_log_ruleId_documentId_eventKey` " +
            "ON `rule_log` (`ruleId`, `documentId`, `eventKey`)"

    const val INDEX_RULE_LOG_AT: String = "CREATE INDEX IF NOT EXISTS `index_rule_log_at` ON `rule_log` (`at`)"

    val statements: List<String> = listOf(
        CREATE_AUTOMATION_RULE,
        INDEX_AUTOMATION_RULE_POSITION,
        CREATE_RULE_LOG,
        INDEX_RULE_LOG_EVENT,
        INDEX_RULE_LOG_AT,
    )
}

/** The migration from schema 13 to 14. Registered in `DatabaseFactory`. */
object MIGRATION_13_14 : Migration(13, 14) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationRules.statements.forEach { connection.execSQL(it) }
    }
}
