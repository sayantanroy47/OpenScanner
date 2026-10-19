// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 20 to 21 (M2 phase 6.6, FR-LIB-013 to 017, FR-UX-013, FR-LIB-016): notes, linked documents, people and their assignments, application
 * kits and their checklists, the Home tiles, `document.sensitive`, the soft-delete of a note, and `document.barcodeFormat`.
 *
 * Written by hand, like [MigrationSend], and additive throughout: six new tables and two columns, one with a default, so no existing
 * row changes. Each statement is what Room would generate for the entities in `ShelfEntities.kt` and `Entities.kt`, with the same
 * index names, so Room's validation finds exactly what it expects.
 *
 * The statements are the source of truth the device test (`MigrationShelvesTest`) checks against the exported `21.json`.
 */
object MigrationShelves {
    val statements: List<String> = listOf(
        // document_note (FR-LIB-014). `deletedAt` is the soft delete that makes a deleted note undoable until it is purged.
        """
        CREATE TABLE IF NOT EXISTS `document_note` (
            `id` TEXT NOT NULL,
            `documentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `body` TEXT,
            `audioPath` TEXT,
            `durationMs` INTEGER,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            `deletedAt` INTEGER,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_document_note_documentId` ON `document_note` (`documentId`)",

        // linked_document (FR-LIB-014, linked documents)
        """
        CREATE TABLE IF NOT EXISTS `linked_document` (
            `documentId` TEXT NOT NULL,
            `linkedId` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`documentId`, `linkedId`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`linkedId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_linked_document_linkedId` ON `linked_document` (`linkedId`)",

        // person (FR-LIB-015)
        """
        CREATE TABLE IF NOT EXISTS `person` (
            `id` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),

        // document_person (FR-LIB-015, with the expiry of each assignment)
        """
        CREATE TABLE IF NOT EXISTS `document_person` (
            `documentId` TEXT NOT NULL,
            `personId` TEXT NOT NULL,
            `expiresAt` INTEGER DEFAULT NULL,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`documentId`, `personId`),
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`personId`) REFERENCES `person`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_document_person_personId` ON `document_person` (`personId`)",

        // kit (FR-LIB-017)
        """
        CREATE TABLE IF NOT EXISTS `kit` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `template` TEXT,
            `sizeCapBytes` INTEGER,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),

        // kit_item (FR-LIB-017, one checklist line)
        """
        CREATE TABLE IF NOT EXISTS `kit_item` (
            `id` TEXT NOT NULL,
            `kitId` TEXT NOT NULL,
            `label` TEXT NOT NULL,
            `templateKey` TEXT,
            `documentId` TEXT,
            `position` INTEGER NOT NULL,
            `capBytes` INTEGER,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`kitId`) REFERENCES `kit`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_kit_item_kitId` ON `kit_item` (`kitId`)",
        "CREATE INDEX IF NOT EXISTS `index_kit_item_documentId` ON `kit_item` (`documentId`)",

        // home_tile (FR-UX-013)
        """
        CREATE TABLE IF NOT EXISTS `home_tile` (
            `id` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `targetId` TEXT NOT NULL,
            `position` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_home_tile_kind_targetId` ON `home_tile` (`kind`, `targetId`)",

        // document.sensitive (FR-LIB-016): every existing row is not sensitive.
        "ALTER TABLE `document` ADD COLUMN `sensitive` INTEGER NOT NULL DEFAULT 0",
        // document.barcodeFormat (FR-LIB-016): the symbology the reader reported for `barcode`, or null for a row captured before
        // this column, which the card redraw reads by the text's shape instead.
        "ALTER TABLE `document` ADD COLUMN `barcodeFormat` TEXT DEFAULT NULL",
    )
}

/** The migration from schema 20 to 21. Registered in `DatabaseFactory`, last in the list. */
object MIGRATION_20_21 : Migration(20, 21) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationShelves.statements.forEach { connection.execSQL(it) }
    }
}
