// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 9 to 10 (M2 phase 2.1, FR-LIB-002): folders, tags and the document-tag join, and `document.folderId`.
 *
 * Written by hand rather than as an `AutoMigration` because the phase's own schema is the reference, and each statement here
 * is what Room would generate for the entities in `Entities.kt`: the same index names, so Room's validation finds exactly
 * what it expects. Everything is additive: new tables and one nullable column, so no existing row changes.
 *
 * `document.pinned` and `document.color` already exist (schema 1 and 2) and are the pin and the colour label. They need no
 * column here.
 *
 * The statements are the source of truth the device test (`MigrationTest.migrate9To10...`) validates against the exported
 * `10.json`.
 */
object MigrationOrganize {
    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `folder` (
            `id` TEXT NOT NULL,
            `parentId` TEXT,
            `name` TEXT NOT NULL,
            `color` TEXT,
            `sortOrder` INTEGER NOT NULL DEFAULT 0,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`parentId`) REFERENCES `folder`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_folder_parentId` ON `folder` (`parentId`)",
        """
        CREATE TABLE IF NOT EXISTS `tag` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tag_name` ON `tag` (`name`)",
        """
        CREATE TABLE IF NOT EXISTS `document_tag` (
            `documentId` TEXT NOT NULL,
            `tagId` TEXT NOT NULL,
            PRIMARY KEY(`documentId`, `tagId`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`tagId`) REFERENCES `tag`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_document_tag_tagId` ON `document_tag` (`tagId`)",
        "ALTER TABLE `document` ADD COLUMN `folderId` TEXT DEFAULT NULL",
        "CREATE INDEX IF NOT EXISTS `index_document_folderId` ON `document` (`folderId`)",
    )
}

/** The migration from schema 9 to 10. Registered in `DatabaseFactory`. */
object MIGRATION_9_10 : Migration(9, 10) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationOrganize.statements.forEach { connection.execSQL(it) }
    }
}
