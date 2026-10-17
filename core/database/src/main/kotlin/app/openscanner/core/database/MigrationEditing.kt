// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema 23 to 24 (M5 phase 5.5, FR-LIB-012, FR-WFL-003).
 *
 * Three things change. `version.sizeBytes` (new, defaulted to 0 for the snapshots that already exist, whose size is unknown) lets the
 * History screen show each version's size and the storage a document's history costs. Two tables hold saved recipes: `recipe`, and
 * `recipe_run` with its `recipe_run_item` rows, which are a batch run's progress so a killed run resumes. Written by hand, in the
 * style of [MigrationSend]: each statement is what Room generates for the entity beside it, with the same index and key names, so
 * Room's validation finds exactly what it expects.
 */
object MigrationEditing {
    const val ADD_VERSION_SIZE: String = "ALTER TABLE `version` ADD COLUMN `sizeBytes` INTEGER NOT NULL DEFAULT 0"

    const val CREATE_RECIPE: String =
        "CREATE TABLE IF NOT EXISTS `recipe` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `definition` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    const val CREATE_RECIPE_RUN: String =
        "CREATE TABLE IF NOT EXISTS `recipe_run` (`id` TEXT NOT NULL, `recipeJson` TEXT NOT NULL, " +
            "`finished` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    const val CREATE_RECIPE_RUN_ITEM: String =
        "CREATE TABLE IF NOT EXISTS `recipe_run_item` (`runId` TEXT NOT NULL, `documentId` TEXT NOT NULL, " +
            "`position` INTEGER NOT NULL, `sourcePath` TEXT NOT NULL, `title` TEXT NOT NULL, `state` TEXT NOT NULL, " +
            "`completedSteps` INTEGER NOT NULL, `failedStep` TEXT, `reasonKey` TEXT, `publishedId` TEXT, " +
            "PRIMARY KEY(`runId`, `documentId`), " +
            "FOREIGN KEY(`runId`) REFERENCES `recipe_run`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"

    const val ADD_VERSION_KIND: String = "ALTER TABLE `version` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'pdf'"

    /** The scan documents' snapshots were JSON page lists, written as `.json` files; the others are PDF copies. */
    const val BACKFILL_VERSION_KIND: String = "UPDATE `version` SET `kind` = 'manifest' WHERE `path` LIKE '%.json'"

    val statements: List<String> = listOf(
        ADD_VERSION_SIZE,
        ADD_VERSION_KIND,
        BACKFILL_VERSION_KIND,
        CREATE_RECIPE,
        CREATE_RECIPE_RUN,
        CREATE_RECIPE_RUN_ITEM,
    )
}

/** The migration from schema 23 to 24. Registered last in `OpenScannerDatabase`'s `addMigrations`. */
object MIGRATION_23_24 : Migration(23, 24) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MigrationEditing.statements.forEach { connection.execSQL(it) }
    }
}
