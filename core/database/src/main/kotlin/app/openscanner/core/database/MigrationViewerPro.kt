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
 * Schema 18 to 19 (M4 4.4): `pdf_view_state` gains `trimMargins`, a flag that is off for every existing row.
 *
 * The migration is additive, a single column with a default, so nothing that exists changes. The schema JSON for version 19 is
 * written by the build that compiles it. Its place in the chain follows 17 to 18, which another phase owns.
 */
object MIGRATION_18_19 : Migration(18, 19) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(ADD_TRIM_MARGINS.trimIndent())
    }
}
