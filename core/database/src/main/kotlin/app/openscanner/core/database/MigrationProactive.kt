// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 11 to 12, for proactive and linked documents (M6 phase 6.3, FR-AI-011, FR-AI-015, FR-AI-016).
 *
 * Five new tables and nothing else: no existing row or column changes, so the migration is additive and can be applied to any
 * library at version 11.
 *
 * - `document_due`: dates read from the text (due, expiry, appointment, renewal) with the state the person gave them.
 * - `document_action`: requests read from the text that are not dates (sign, pay, reply, return, bring, call, confirm).
 * - `page_fingerprint`: each page's perceptual hash and blank-page verdict, for duplicate detection and the blank warning.
 * - `document_reference`: reference numbers read from the text, normalised, for "See also".
 * - `document_link`: the links the person made between two documents, with their kind.
 *
 * Written by hand, like the earlier migrations, so the SQL is readable here. Each statement is what Room generates for the
 * entities in `ProactiveEntities.kt`: the same index names, the same foreign keys, `ON DELETE CASCADE` everywhere, so Room's
 * validation on open finds exactly what it expects. The schema JSON (`schemas/.../12.json`) is written by the build and is the
 * record the device test (`MigrationProactiveTest`) is checked against.
 */
object MigrationProactive {
    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `document_due` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `documentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `dueDate` TEXT NOT NULL,
            `literal` TEXT NOT NULL,
            `pageIndex` INTEGER NOT NULL,
            `confidence` REAL NOT NULL,
            `state` TEXT NOT NULL,
            `reminderAt` INTEGER,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_document_due_documentId_kind_dueDate` " +
            "ON `document_due` (`documentId`, `kind`, `dueDate`)",
        """
        CREATE TABLE IF NOT EXISTS `page_fingerprint` (
            `pageId` TEXT NOT NULL,
            `documentId` TEXT NOT NULL,
            `pageIndex` INTEGER NOT NULL,
            `dhash` INTEGER NOT NULL,
            `blank` INTEGER NOT NULL,
            `computedAt` INTEGER NOT NULL,
            PRIMARY KEY(`pageId`),
            FOREIGN KEY(`pageId`) REFERENCES `page`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_page_fingerprint_documentId` ON `page_fingerprint` (`documentId`)",
        "CREATE INDEX IF NOT EXISTS `index_page_fingerprint_pageIndex` ON `page_fingerprint` (`pageIndex`)",
        """
        CREATE TABLE IF NOT EXISTS `document_reference` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `documentId` TEXT NOT NULL,
            `value` TEXT NOT NULL,
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_document_reference_documentId_value` " +
            "ON `document_reference` (`documentId`, `value`)",
        "CREATE INDEX IF NOT EXISTS `index_document_reference_value` ON `document_reference` (`value`)",
        """
        CREATE TABLE IF NOT EXISTS `document_link` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `fromDocumentId` TEXT NOT NULL,
            `toDocumentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            FOREIGN KEY(`fromDocumentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`toDocumentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_document_link_fromDocumentId_toDocumentId` " +
            "ON `document_link` (`fromDocumentId`, `toDocumentId`)",
        "CREATE INDEX IF NOT EXISTS `index_document_link_toDocumentId` ON `document_link` (`toDocumentId`)",
        """
        CREATE TABLE IF NOT EXISTS `document_action` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `documentId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `literal` TEXT NOT NULL,
            `itemKey` TEXT NOT NULL,
            `pageIndex` INTEGER NOT NULL,
            `confidence` REAL NOT NULL,
            `state` TEXT NOT NULL,
            `reminderAt` INTEGER,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_document_action_documentId_itemKey` " +
            "ON `document_action` (`documentId`, `itemKey`)",
    )
}

/** The migration from schema 11 to 12. Registered in `DatabaseFactory`. */
object MIGRATION_11_12 : Migration(11, 12) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationProactive.statements.forEach { connection.execSQL(it) }
    }
}
