// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The statements of schema 26 to 27 (Milestone R, phase R.5, decision D2): the library's two new document columns. Both are
 * nullable and additive, so no existing row changes and nothing needs backfilling by SQL: `first_line` is filled by the OCR save
 * and by the library's own backfill, which reads the page text this migration does not touch.
 *
 * Written by hand, in the style of [MigrationShelves]: the statements are what Room generates for the two columns on
 * [DocumentEntity], so Room's validation finds exactly the columns it expects.
 */
object MigrationFirstLine {
    const val ADD_FIRST_LINE: String = "ALTER TABLE `document` ADD COLUMN `first_line` TEXT DEFAULT NULL"

    const val ADD_SOURCE_APP: String = "ALTER TABLE `document` ADD COLUMN `source_app` TEXT DEFAULT NULL"

    val statements: List<String> = listOf(ADD_FIRST_LINE, ADD_SOURCE_APP)
}

/** The migration from schema 26 to 27. Registered in `DatabaseFactory`. */
object MIGRATION_26_27 : Migration(26, 27) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationFirstLine.statements.forEach { connection.execSQL(it) }
    }
}
