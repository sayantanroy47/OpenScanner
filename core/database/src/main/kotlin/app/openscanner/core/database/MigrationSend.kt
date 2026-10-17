// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 11 to 12 (M2 phase 2.4, FR-SND-007): the `upload_job` table, the upload queue's memory.
 *
 * One new table with a unique index on (documentId, destinationId), and nothing in an existing table changes. Written by
 * hand, not as an `AutoMigration`, because the schemas before it were merged from parallel phases and no `11.json` was
 * exported to generate from. Each statement is what Room generates for [UploadJobEntity], with the same index names, so
 * Room's validation finds exactly what it expects.
 */
object MigrationSend {
    const val CREATE_UPLOAD_JOB: String =
        "CREATE TABLE IF NOT EXISTS `upload_job` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`documentId` TEXT NOT NULL, `destinationId` TEXT NOT NULL, `contentHash` TEXT NOT NULL, " +
            "`displayName` TEXT NOT NULL, `state` TEXT NOT NULL, `inboxRemove` INTEGER NOT NULL, " +
            "`attempts` INTEGER NOT NULL, `remoteId` TEXT, `remoteSize` INTEGER, `resumeToken` TEXT, " +
            "`bytesDone` INTEGER NOT NULL, `bytesTotal` INTEGER NOT NULL, `reasonKey` TEXT, `nextAttemptAt` INTEGER, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"

    const val INDEX_DOCUMENT_DESTINATION: String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_upload_job_documentId_destinationId` " +
            "ON `upload_job` (`documentId`, `destinationId`)"

    const val INDEX_STATE: String = "CREATE INDEX IF NOT EXISTS `index_upload_job_state` ON `upload_job` (`state`)"

    val statements: List<String> = listOf(CREATE_UPLOAD_JOB, INDEX_DOCUMENT_DESTINATION, INDEX_STATE)
}

/** The migration from schema 11 to 12. Registered in `DatabaseFactory`. */
object MIGRATION_11_12 : Migration(11, 12) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationSend.statements.forEach { connection.execSQL(it) }
    }
}
