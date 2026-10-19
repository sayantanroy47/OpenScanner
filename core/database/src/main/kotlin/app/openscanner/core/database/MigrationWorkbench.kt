// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection

/**
 * Schema 22 to 23: no change to the tables.
 *
 * Version 23 was the slot kept for the page workbench (M5 5.1), which stores nothing in the database. The step is still
 * registered so a database at 22 (the signatures build) walks the chain to 24 instead of having no path.
 */
object MIGRATION_22_23 : Migration(22, 23) {
    override suspend fun migrate(connection: SQLiteConnection) = Unit
}
