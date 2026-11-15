// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 30 to 31 (R14c-017): an index on `ai_change.createdAt`.
 *
 * The AI history lists the newest changes first (`AiChangeDao.observeRecent`), and its rows are never deleted, so without the index every
 * change to the table sorted the whole history again, a cost that grew with the years of use. No row or column changes. The statement is
 * the one Room writes for `Index(value = ["createdAt"])` on [AiChangeEntity], so the opened schema matches the entity.
 */
object MigrationSchema31 {
    const val CREATE_AI_CHANGE_CREATED_AT_INDEX: String =
        "CREATE INDEX IF NOT EXISTS `index_ai_change_createdAt` ON `ai_change` (`createdAt`)"
}

/** The migration from schema 30 to 31. Registered in `DatabaseFactory`, in `OpenScannerDatabase.kt`. */
object MIGRATION_30_31 : Migration(30, 31) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(MigrationSchema31.CREATE_AI_CHANGE_CREATED_AT_INDEX)
    }
}
