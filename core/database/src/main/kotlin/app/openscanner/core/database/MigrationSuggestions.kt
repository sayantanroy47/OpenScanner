// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 17 to 18 (M6 6.1: the suggestion inbox, the history of AI changes, the personal classifier, correspondents and custom
 * typed fields).
 *
 * Everything is additive: five new tables and one nullable column, `document.correspondentId`, so no existing row changes. The
 * statements are what Room generates for the entities in `SuggestEntities.kt` (the same index names, the same foreign keys with
 * cascade), so Room's validation on open finds exactly the schema it expects. Identifiers are back-quoted, as Room quotes them.
 *
 * `MigrationSuggestionsTest` (androidTest, unrun in this phase) checks these statements against the exported `18.json`.
 */
object MigrationSuggestions {
    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `suggestion` (
            `id` TEXT NOT NULL,
            `documentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `value` TEXT NOT NULL,
            `targetId` TEXT,
            `confidence` REAL NOT NULL,
            `reason` TEXT NOT NULL,
            `pageId` TEXT,
            `pageIndex` INTEGER,
            `boxLeft` REAL,
            `boxTop` REAL,
            `boxRight` REAL,
            `boxBottom` REAL,
            `status` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            `resolvedAt` INTEGER,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_suggestion_documentId` ON `suggestion` (`documentId`)",
        "CREATE INDEX IF NOT EXISTS `index_suggestion_status` ON `suggestion` (`status`)",
        """
        CREATE TABLE IF NOT EXISTS `ai_change` (
            `id` TEXT NOT NULL,
            `documentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `source` TEXT NOT NULL,
            `oldValue` TEXT NOT NULL,
            `newValue` TEXT NOT NULL,
            `suggestionId` TEXT,
            `createdAt` INTEGER NOT NULL,
            `undoneAt` INTEGER,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_ai_change_documentId` ON `ai_change` (`documentId`)",
        """
        CREATE TABLE IF NOT EXISTS `classifier_example` (
            `documentId` TEXT NOT NULL,
            `labelKind` TEXT NOT NULL,
            `label` TEXT NOT NULL,
            `tokens` TEXT NOT NULL,
            `learnedAt` INTEGER NOT NULL,
            PRIMARY KEY(`documentId`, `labelKind`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_classifier_example_labelKind` ON `classifier_example` (`labelKind`)",
        """
        CREATE TABLE IF NOT EXISTS `correspondent` (
            `id` TEXT NOT NULL,
            `matchKey` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `taxId` TEXT,
            `iban` TEXT,
            `logoHash` INTEGER,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_correspondent_matchKey` ON `correspondent` (`matchKey`)",
        "ALTER TABLE `document` ADD COLUMN `correspondentId` TEXT DEFAULT NULL",
        "CREATE INDEX IF NOT EXISTS `index_document_correspondentId` ON `document` (`correspondentId`)",
        """
        CREATE TABLE IF NOT EXISTS `custom_field_def` (
            `id` TEXT NOT NULL,
            `docType` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `choices` TEXT NOT NULL,
            `sortOrder` INTEGER NOT NULL DEFAULT 0,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_custom_field_def_docType` ON `custom_field_def` (`docType`)",
        """
        CREATE TABLE IF NOT EXISTS `custom_field_value` (
            `documentId` TEXT NOT NULL,
            `fieldId` TEXT NOT NULL,
            `value` TEXT NOT NULL,
            `source` TEXT NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`documentId`, `fieldId`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`fieldId`) REFERENCES `custom_field_def`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_custom_field_value_fieldId` ON `custom_field_value` (`fieldId`)",
    )
}

/** The migration from schema 17 to 18 (M6 6.1). Registered in `DatabaseFactory`. Named by its numbers, as the other migrations are. */
object MIGRATION_17_18 : Migration(17, 18) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationSuggestions.statements.forEach { connection.execSQL(it) }
    }
}
