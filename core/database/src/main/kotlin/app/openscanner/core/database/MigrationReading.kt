// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** The table that remembers where each PDF was read, its theme and keep-awake switch (M3 3.2, FR-VWR-006). */
private const val CREATE_PDF_READING_STATE = """
CREATE TABLE IF NOT EXISTS `pdf_reading_state` (
    `documentId` TEXT NOT NULL,
    `theme` TEXT NOT NULL,
    `pageIndex` INTEGER NOT NULL,
    `pageFraction` REAL NOT NULL,
    `zoom` REAL NOT NULL,
    `keepAwake` INTEGER NOT NULL,
    `updatedAt` INTEGER NOT NULL,
    PRIMARY KEY(`documentId`),
    FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
)
"""

/** The recent list of PDFs opened from outside the library (M3 3.2, FR-VWR-008). */
private const val CREATE_EXTERNAL_PDF = """
CREATE TABLE IF NOT EXISTS `external_pdf` (
    `uri` TEXT NOT NULL,
    `displayName` TEXT NOT NULL,
    `lastOpened` INTEGER NOT NULL,
    `readPersisted` INTEGER NOT NULL,
    PRIMARY KEY(`uri`)
)
"""

/**
 * Schema 13 to 14 (M3 3.2): `pdf_reading_state` and `external_pdf` arrive, and nothing that exists changes.
 *
 * Both tables are new and additive. The password a person chose to remember is not in either of them: it is sealed in the
 * app's secret store (FR-SEC-005), so a copy of the database never holds it.
 */
object MIGRATION_13_14 : Migration(13, 14) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(CREATE_PDF_READING_STATE.trimIndent())
        connection.execSQL(CREATE_EXTERNAL_PDF.trimIndent())
    }
}
