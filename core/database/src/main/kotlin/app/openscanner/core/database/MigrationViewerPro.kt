// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** The trim-margins flag of a PDF's view (M4 4.4, FR-VWR-012). Existing rows read as off. */
private const val ADD_TRIM_MARGINS = """
ALTER TABLE `pdf_view_state` ADD COLUMN `trimMargins` INTEGER NOT NULL DEFAULT 0
"""

/**
 * Schema 13 to 14 (M4 4.4): `pdf_view_state` gains `trimMargins`, a flag that is off for every existing row.
 *
 * The migration is additive, a single column with a default, so nothing that exists changes and a database still on schema 13
 * is read by this build without damage. The schema JSON for version 14 is written by the build that compiles it.
 */
object MIGRATION_13_14 : Migration(13, 14) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(ADD_TRIM_MARGINS.trimIndent())
    }
}
