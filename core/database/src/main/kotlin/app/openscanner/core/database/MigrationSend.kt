// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.AutoMigrationSpec

/**
 * Schema version 9 to 10 (phase 2.4, FR-SND-007): the `upload_job` table, the upload queue's memory.
 *
 * The change is one new table with a unique index on (documentId, destinationId), and nothing in an existing table changes.
 * Room can generate that from the entity alone, so the migration is an `AutoMigration` and this spec exists to say so
 * explicitly where a reader will look for it. The table's definition is [UploadJobEntity]; `schemas/10.json` is its record.
 */
class MigrationSend9To10 : AutoMigrationSpec
