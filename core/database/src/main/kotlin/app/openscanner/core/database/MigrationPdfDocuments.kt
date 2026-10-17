// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** The table that remembers how each PDF document was laid out (M3 3.1, FR-VWR-002). */
private const val CREATE_PDF_VIEW_STATE = """
CREATE TABLE IF NOT EXISTS `pdf_view_state` (
    `documentId` TEXT NOT NULL,
    `viewMode` TEXT NOT NULL,
    `updatedAt` INTEGER NOT NULL,
    PRIMARY KEY(`documentId`),
    FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
)
"""

/**
 * Schema 12 to 13 (M3 3.1): the `pdf_view_state` table arrives, and nothing that exists changes.
 *
 * A PDF document needs no column of its own: `document.kind` has held `PDF` since schema 1, and a PDF document's page count,
 * size and cover are written into the columns scans already use. The one thing new is the per-document view mode. The
 * migration is additive, so an install that stays on schema 12 for any reason is not damaged by the newer build reading it.
 */
object MIGRATION_12_13 : Migration(12, 13) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(CREATE_PDF_VIEW_STATE.trimIndent())
    }
}
