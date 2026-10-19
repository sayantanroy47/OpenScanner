// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 24 to 25 (M7 phase 7.1, FR-SND-008): the `destination_profile` table. It is new and nothing that exists changes, so the
 * migration is one additive statement. Written by hand, in the style of [MigrationSend]: the statement is what Room generates for
 * [DestinationProfileEntity], so Room's validation finds exactly the table it expects.
 */
object MigrationProfiles {
    const val CREATE_DESTINATION_PROFILE: String =
        "CREATE TABLE IF NOT EXISTS `destination_profile` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`name` TEXT NOT NULL, `destinationId` TEXT NOT NULL, `subfolder` TEXT, `format` TEXT NOT NULL, " +
            "`namingTemplate` TEXT, `compressionPresetId` TEXT, `hasPassword` INTEGER NOT NULL, " +
            "`conflict` TEXT NOT NULL, `position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"

    val statements: List<String> = listOf(CREATE_DESTINATION_PROFILE)
}

/** The migration from schema 24 to 25. Registered in `DatabaseFactory`. */
object MIGRATION_24_25 : Migration(24, 25) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationProfiles.statements.forEach { connection.execSQL(it) }
    }
}
