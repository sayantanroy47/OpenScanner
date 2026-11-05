// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import app.openscanner.core.model.NameSortKey

/**
 * Schema 28 to 29: the five schema decisions of the 2026-10-29 review, in one migration.
 *
 * - **A14-007** `document.pdfCopyOf` and `document.pdfCopySourceAt`: a PDF made from a scan for the PDF tools names its scan, so the
 *   tools reuse it instead of adding a new copy per tap. A foreign key with SET NULL, added with `ALTER TABLE ... ADD COLUMN ...
 *   REFERENCES`, which SQLite allows for a column whose default is NULL: the document table is not rebuilt.
 * - **A9-D01** `document.contentSha256`, indexed: the hash of the file a document was imported from, so importing it again warns.
 *   Existing rows stay NULL; an older PDF import is hashed on demand, only when a file of the same size is imported (no worker, no
 *   pass over every file at upgrade time).
 * - **A10-104** `document.exportSizeBytes`: the size of the last export, for the Files app.
 * - **A14b-006** `document.sortTitle` and `sortKey` on folder, tag, expense_category, person, kit, correspondent and custom_field_def:
 *   the [NameSortKey] each name is sorted by. Filled here, in Kotlin, for every existing row.
 * - **X3-006** `upload_job.documentId` becomes a foreign key to the document with ON DELETE CASCADE. SQLite cannot add a constraint
 *   to an existing column, so the table is rebuilt: rows whose document is already gone are left behind (they could only fail), every
 *   other row is copied with its id, and the AUTOINCREMENT counter is kept, so a job id a pending worker holds is never reused.
 *
 * Every statement is what Room generates for the entities, with the same index names, so Room's validation finds what it expects.
 * Room runs a migration inside one transaction: a failure part-way rolls all of it back and the library is as it was.
 */
object MigrationSchema29 {
    const val ADD_PDF_COPY_OF: String =
        "ALTER TABLE `document` ADD COLUMN `pdfCopyOf` TEXT DEFAULT NULL " +
            "REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL"
    const val ADD_PDF_COPY_SOURCE_AT: String = "ALTER TABLE `document` ADD COLUMN `pdfCopySourceAt` INTEGER DEFAULT NULL"
    const val ADD_CONTENT_SHA256: String = "ALTER TABLE `document` ADD COLUMN `contentSha256` TEXT DEFAULT NULL"
    const val ADD_EXPORT_SIZE: String = "ALTER TABLE `document` ADD COLUMN `exportSizeBytes` INTEGER DEFAULT NULL"
    const val ADD_SORT_TITLE: String = "ALTER TABLE `document` ADD COLUMN `sortTitle` TEXT NOT NULL DEFAULT ''"
    const val INDEX_PDF_COPY_OF: String = "CREATE INDEX IF NOT EXISTS `index_document_pdfCopyOf` ON `document` (`pdfCopyOf`)"
    const val INDEX_CONTENT_SHA256: String =
        "CREATE INDEX IF NOT EXISTS `index_document_contentSha256` ON `document` (`contentSha256`)"

    /** The tables whose `name` gains a `sortKey`, in the order they are filled. */
    val NAMED_TABLES: List<String> =
        listOf("folder", "tag", "expense_category", "person", "kit", "correspondent", "custom_field_def")

    fun addSortKey(table: String): String = "ALTER TABLE `$table` ADD COLUMN `sortKey` TEXT NOT NULL DEFAULT ''"

    const val CREATE_UPLOAD_JOB_NEW: String =
        "CREATE TABLE IF NOT EXISTS `_new_upload_job` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`documentId` TEXT NOT NULL, `destinationId` TEXT NOT NULL, `contentHash` TEXT NOT NULL, " +
            "`displayName` TEXT NOT NULL, `state` TEXT NOT NULL, `inboxRemove` INTEGER NOT NULL, " +
            "`attempts` INTEGER NOT NULL, `remoteId` TEXT, `remoteSize` INTEGER, `resumeToken` TEXT, " +
            "`bytesDone` INTEGER NOT NULL, `bytesTotal` INTEGER NOT NULL, `reasonKey` TEXT, `nextAttemptAt` INTEGER, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "FOREIGN KEY(`documentId`) REFERENCES `document`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"

    private const val UPLOAD_JOB_COLUMNS: String =
        "`id`, `documentId`, `destinationId`, `contentHash`, `displayName`, `state`, `inboxRemove`, `attempts`, `remoteId`, " +
            "`remoteSize`, `resumeToken`, `bytesDone`, `bytesTotal`, `reasonKey`, `nextAttemptAt`, `createdAt`, `updatedAt`"

    /** Copies every queue row whose document still exists; the rest name nothing and are dropped with the old table. */
    const val COPY_UPLOAD_JOBS: String =
        "INSERT INTO `_new_upload_job` ($UPLOAD_JOB_COLUMNS) SELECT $UPLOAD_JOB_COLUMNS FROM `upload_job` " +
            "WHERE `documentId` IN (SELECT `id` FROM `document`)"
    const val DROP_UPLOAD_JOB: String = "DROP TABLE `upload_job`"
    const val RENAME_UPLOAD_JOB: String = "ALTER TABLE `_new_upload_job` RENAME TO `upload_job`"
    const val INDEX_UPLOAD_DOCUMENT_DESTINATION: String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_upload_job_documentId_destinationId` " +
            "ON `upload_job` (`documentId`, `destinationId`)"
    const val INDEX_UPLOAD_STATE: String = "CREATE INDEX IF NOT EXISTS `index_upload_job_state` ON `upload_job` (`state`)"

    const val SELECT_UPLOAD_SEQUENCE: String = "SELECT seq FROM sqlite_sequence WHERE name = 'upload_job'"

    /** The document columns and indexes, in order. */
    val documentStatements: List<String> = listOf(
        ADD_PDF_COPY_OF,
        ADD_PDF_COPY_SOURCE_AT,
        ADD_CONTENT_SHA256,
        ADD_EXPORT_SIZE,
        ADD_SORT_TITLE,
        INDEX_PDF_COPY_OF,
        INDEX_CONTENT_SHA256,
    )

    /** The upload queue's rebuild, in order. */
    val uploadJobStatements: List<String> = listOf(
        CREATE_UPLOAD_JOB_NEW,
        COPY_UPLOAD_JOBS,
        DROP_UPLOAD_JOB,
        RENAME_UPLOAD_JOB,
        INDEX_UPLOAD_DOCUMENT_DESTINATION,
        INDEX_UPLOAD_STATE,
    )

    /**
     * Fills `[keyColumn]` of [table] from `[nameColumn]` for every row. The rows are read first and written after, with one prepared
     * statement reused, so a library of thousands of documents is one read and one short write each.
     */
    internal fun fillSortKeys(connection: SQLiteConnection, table: String, nameColumn: String, keyColumn: String) {
        val rows = ArrayList<Pair<String, String>>()
        connection.prepare("SELECT `id`, `$nameColumn` FROM `$table`").use { row ->
            while (row.step()) {
                rows += row.getText(0) to (if (row.isNull(1)) "" else row.getText(1))
            }
        }
        if (rows.isEmpty()) return
        connection.prepare("UPDATE `$table` SET `$keyColumn` = ? WHERE `id` = ?").use { update ->
            rows.forEach { (id, name) ->
                update.bindText(1, NameSortKey.of(name))
                update.bindText(2, id)
                update.step()
                update.reset()
                update.clearBindings()
            }
        }
    }
}

/** The migration from schema 28 to 29. Registered in `DatabaseFactory`. */
object MIGRATION_28_29 : Migration(28, 29) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationSchema29.documentStatements.forEach { connection.execSQL(it) }
        MigrationSchema29.NAMED_TABLES.forEach { connection.execSQL(MigrationSchema29.addSortKey(it)) }

        MigrationSchema29.fillSortKeys(connection, table = "document", nameColumn = "title", keyColumn = "sortTitle")
        MigrationSchema29.NAMED_TABLES.forEach { table ->
            MigrationSchema29.fillSortKeys(connection, table = table, nameColumn = "name", keyColumn = "sortKey")
        }

        // The highest job id ever handed out, which the rebuild must not hand out again.
        val sequence = connection.prepare(MigrationSchema29.SELECT_UPLOAD_SEQUENCE).use { row ->
            if (row.step() && !row.isNull(0)) row.getLong(0) else null
        }
        MigrationSchema29.uploadJobStatements.forEach { connection.execSQL(it) }
        if (sequence != null) {
            // The copy set the counter to the highest id it copied, which is lower when the newest jobs were pruned or orphaned.
            connection.execSQL("UPDATE sqlite_sequence SET seq = $sequence WHERE name = 'upload_job' AND seq < $sequence")
            connection.execSQL(
                "INSERT INTO sqlite_sequence (name, seq) SELECT 'upload_job', $sequence " +
                    "WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'upload_job')",
            )
        }
    }
}
