// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 25 to 26 (Milestone R, phase R.2, decision D3): the generic Trash's `trash_item` table. It is new and nothing that
 * exists changes, so the migration is one additive statement. Written by hand, in the style of [MigrationProfiles]: the
 * statement is what Room generates for [TrashItemEntity], so Room's validation finds exactly the table it expects.
 */
object MigrationTrash {
    const val CREATE_TRASH_ITEM: String =
        "CREATE TABLE IF NOT EXISTS `trash_item` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `ownerRef` TEXT NOT NULL, " +
            "`origin` TEXT, `title` TEXT NOT NULL, `payload` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
            "`deletedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    val statements: List<String> = listOf(CREATE_TRASH_ITEM)
}

/** The migration from schema 25 to 26. Registered in `DatabaseFactory`. */
object MIGRATION_25_26 : Migration(25, 26) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationTrash.statements.forEach { connection.execSQL(it) }
    }
}
