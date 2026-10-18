// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 9 -> 10, for auto-naming (M1 2.3-02, 2.3-04, FR-AI-003, FR-AI-004).
 *
 * Two additive changes, each written out here so the migration can be read without the entity classes:
 *
 * - `document.titleLocked`: a flag that stops automatic naming from renaming a document the person named. It defaults to
 *   1, so every document that already exists is locked and keeps its title; only documents made from now on are named.
 * - `extracted_field`: the document date, issuer and title read from the recognised text, each with the page and box it
 *   came from and its confidence. It is one row per field per document, and it goes with its document and its page.
 *
 * The SQL must match what Room generates from the entities, because Room checks the table against them when the database
 * opens; the schema JSON written by the build (`schemas/…/10.json`) is the record the migration test is checked against.
 */
object MIGRATION_9_10 : Migration(9, 10) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(ADD_TITLE_LOCKED)
        connection.execSQL(CREATE_EXTRACTED_FIELD)
        connection.execSQL(CREATE_INDEX_DOCUMENT_FIELD)
        connection.execSQL(CREATE_INDEX_PAGE)
    }

    const val ADD_TITLE_LOCKED: String =
        "ALTER TABLE `document` ADD COLUMN `titleLocked` INTEGER NOT NULL DEFAULT 1"

    const val CREATE_EXTRACTED_FIELD: String =
        "CREATE TABLE IF NOT EXISTS `extracted_field` (" +
            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`documentId` TEXT NOT NULL, " +
            "`pageId` TEXT NOT NULL, " +
            "`field` TEXT NOT NULL, " +
            "`value` TEXT NOT NULL, " +
            "`literal` TEXT NOT NULL, " +
            "`pageIndex` INTEGER NOT NULL, " +
            "`boxLeft` REAL NOT NULL, " +
            "`boxTop` REAL NOT NULL, " +
            "`boxRight` REAL NOT NULL, " +
            "`boxBottom` REAL NOT NULL, " +
            "`confidence` REAL NOT NULL, " +
            "`extractedAt` INTEGER NOT NULL, " +
            "FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
            "FOREIGN KEY(`pageId`) REFERENCES `page`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"

    const val CREATE_INDEX_DOCUMENT_FIELD: String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_extracted_field_documentId_field` " +
            "ON `extracted_field` (`documentId`, `field`)"

    const val CREATE_INDEX_PAGE: String =
        "CREATE INDEX IF NOT EXISTS `index_extracted_field_pageId` ON `extracted_field` (`pageId`)"
}
