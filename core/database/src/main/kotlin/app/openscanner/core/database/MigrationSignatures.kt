// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** The signature library: one row per signature, initials or stamp (M3 3.4, FR-SIG-002). */
private const val CREATE_SIGNATURE_ASSET = """
CREATE TABLE IF NOT EXISTS `signature_asset` (
    `id` TEXT NOT NULL,
    `kind` TEXT NOT NULL,
    `label` TEXT NOT NULL,
    `widthPx` INTEGER NOT NULL,
    `heightPx` INTEGER NOT NULL,
    `createdAt` INTEGER NOT NULL,
    PRIMARY KEY(`id`)
)
"""

/** The signatures placed on pages and not yet finalised (M3 3.4, FR-SIG-004). */
private const val CREATE_SIGNATURE_PLACEMENT = """
CREATE TABLE IF NOT EXISTS `signature_placement` (
    `id` TEXT NOT NULL,
    `documentId` TEXT NOT NULL,
    `pageIndex` INTEGER NOT NULL,
    `centreX` REAL NOT NULL,
    `centreY` REAL NOT NULL,
    `widthPt` REAL NOT NULL,
    `heightPt` REAL NOT NULL,
    `rotationDegrees` REAL NOT NULL,
    `assetId` TEXT,
    `colourRgb` INTEGER,
    `stampText` TEXT,
    `updatedAt` INTEGER NOT NULL,
    PRIMARY KEY(`id`),
    FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
    FOREIGN KEY(`assetId`) REFERENCES `signature_asset`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
)
"""

private const val INDEX_PLACEMENT_DOCUMENT =
    "CREATE INDEX IF NOT EXISTS `index_signature_placement_documentId` ON `signature_placement` (`documentId`)"

private const val INDEX_PLACEMENT_ASSET =
    "CREATE INDEX IF NOT EXISTS `index_signature_placement_assetId` ON `signature_placement` (`assetId`)"

/**
 * Schema 21 to 22 (M3 3.4, numbered by the owner): the signature library (`signature_asset`) and the placements that wait for finalising
 * (`signature_placement`). Both tables are new and nothing that exists changes, so the migration is additive.
 *
 * The signature pictures are not columns: they are sealed in the secret store, and a row here only describes one.
 */
object MIGRATION_21_22 : Migration(21, 22) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(CREATE_SIGNATURE_ASSET.trimIndent())
        connection.execSQL(CREATE_SIGNATURE_PLACEMENT.trimIndent())
        connection.execSQL(INDEX_PLACEMENT_DOCUMENT)
        connection.execSQL(INDEX_PLACEMENT_ASSET)
    }
}
