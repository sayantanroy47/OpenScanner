// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 13 to 14 (M6 phase 6.4, FR-AI-014, FR-LIB-010): `text_chunk`, the chunks of each page's text and their vectors,
 * and `saved_search`, the smart folders. Two new tables; nothing that exists changes.
 *
 * Written by hand, as the other merged migrations are, because no `13.json` was exported to generate an `AutoMigration`
 * from. Each statement is what Room generates for [TextChunkEntity] and [SavedSearchEntity], with the same index names.
 */
object MigrationSemantic {
    const val CREATE_TEXT_CHUNK: String =
        "CREATE TABLE IF NOT EXISTS `text_chunk` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`pageId` TEXT NOT NULL, `documentId` TEXT NOT NULL, `chunkIndex` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
            "`embedding` BLOB, `dim` INTEGER NOT NULL, `model` TEXT, `updatedAt` INTEGER NOT NULL, " +
            "FOREIGN KEY(`pageId`) REFERENCES `page`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"

    const val INDEX_CHUNK_PAGE: String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_text_chunk_pageId_chunkIndex` ON `text_chunk` (`pageId`, `chunkIndex`)"

    const val INDEX_CHUNK_DOCUMENT: String =
        "CREATE INDEX IF NOT EXISTS `index_text_chunk_documentId` ON `text_chunk` (`documentId`)"

    const val CREATE_SAVED_SEARCH: String =
        "CREATE TABLE IF NOT EXISTS `saved_search` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
            "`queryText` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    const val INDEX_SAVED_SEARCH_CREATED: String =
        "CREATE INDEX IF NOT EXISTS `index_saved_search_createdAt` ON `saved_search` (`createdAt`)"

    val statements: List<String> = listOf(
        CREATE_TEXT_CHUNK,
        INDEX_CHUNK_PAGE,
        INDEX_CHUNK_DOCUMENT,
        CREATE_SAVED_SEARCH,
        INDEX_SAVED_SEARCH_CREATED,
    )
}

/** The migration from schema 13 to 14. Registered in `DatabaseFactory`. */
object MIGRATION_13_14 : Migration(13, 14) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationSemantic.statements.forEach { connection.execSQL(it) }
    }
}
