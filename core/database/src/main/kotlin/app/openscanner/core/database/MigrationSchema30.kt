// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 29 to 30: two one-time clears of stored values that the current rules would no longer produce, and one new column (A8-010).
 *
 * - **A14-X / A9a-X01** `document.first_line`: every subtitle already stored was worked out by the old rule, which took any line with
 *   three letters in a row. They are cleared so the library's backfill works each one out again under the current rule and the
 *   confidence gate. This statement was first in MIGRATION_28_29. It moved here because a device already on schema 29 never runs
 *   28 to 29 again, so the clear would never reach it.
 * - **A9e-022** `correspondent.logoHash`: a letterhead hash of 0 is what a blank first page stored. `LogoHash.bandHash` now returns no
 *   hash for a blank band (A9e-003), but a 0 stored before that still matched every other blank page, so two blank
 *   pages were filed under the same correspondent. Those zeros are cleared to NULL, so they match nothing, and a real letterhead can
 *   be attached to a correspondent that held a zero.
 * - **A8-010** `page.capturedAt`: a new nullable column, the time the page was taken. Rows from before it have no time (NULL), and the
 *   evidence seal then uses the file time and marks that page as such. No value is invented here.
 *
 * Room runs the migration inside one transaction: a failure part-way rolls all three changes back.
 */
object MigrationSchema30 {
    const val CLEAR_FIRST_LINES: String = "UPDATE `document` SET `first_line` = NULL"

    /** A letterhead hash of 0 is what a blank band stored (A9e-022). A real hash of exactly 0 is not told apart from it, and is cleared too. */
    const val CLEAR_BLANK_LOGO_HASHES: String = "UPDATE `correspondent` SET `logoHash` = NULL WHERE `logoHash` = 0"

    /** The page's capture time (A8-010): nullable, so every row that exists keeps NULL until it is written by a capture. */
    const val ADD_PAGE_CAPTURED_AT: String = "ALTER TABLE `page` ADD COLUMN `capturedAt` INTEGER"
}

/** The migration from schema 29 to 30. Registered in `DatabaseFactory`, in `OpenScannerDatabase.kt`. */
object MIGRATION_29_30 : Migration(29, 30) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(MigrationSchema30.CLEAR_FIRST_LINES)
        connection.execSQL(MigrationSchema30.CLEAR_BLANK_LOGO_HASHES)
        connection.execSQL(MigrationSchema30.ADD_PAGE_CAPTURED_AT)
    }
}
