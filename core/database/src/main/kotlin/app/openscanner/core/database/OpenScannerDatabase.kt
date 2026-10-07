// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * The single app database (ADR-0014).
 *
 * One Room 3 database, because the library and search query across features; feature-private state
 * that is never queried with documents goes into that feature's DataStore instead.
 *
 * BundledSQLiteDriver gives one SQLite version with FTS5 compiled in on every API level
 * (ADR-0010), which is what makes Phase 10's word and trigram tables possible.
 */
@Database(
    entities = [
        DocumentEntity::class,
        PageEntity::class,
        OcrResultEntity::class,
        VersionEntity::class,
        ExportPresetEntity::class,
        // The search index. A derived view of the documents, which is why it is its own table: a
        // corrupted index is dropped and rebuilt without touching a single document.
        OcrFtsEntity::class,
    ],
    version = OpenScannerDatabase.VERSION,
    exportSchema = true,
)
abstract class OpenScannerDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    abstract fun pageDao(): PageDao

    abstract fun ocrResultDao(): OcrResultDao

    abstract fun versionDao(): VersionDao

    abstract fun exportPresetDao(): ExportPresetDao

    abstract fun searchDao(): SearchDao

    companion object {
        /**
         * Schema version 2, and the baseline this app ships from.
         *
         * Nothing below version 2 ever shipped, which is why the version was allowed to move this way
         * instead of through a migration: version 2 adds the two search indexes (Phase 10), and the
         * migration for *that* is written by hand rather than auto-migrated, because an FTS5 virtual
         * table is not something Room can infer — its `CREATE VIRTUAL TABLE` statement names the
         * tokenizer, and getting that wrong would produce an index that silently matches nothing.
         *
         * From here on, every schema change ships a `Migration` and a test beside it (ADR-0014:
         * exported schemas and migration tests from the first shipped version).
         */
        const val VERSION: Int = 2

        const val NAME: String = "openscanner.db"
    }
}

/** Builds the database. Kept out of the graph's way so a test can build its own instance. */
object DatabaseFactory {
    fun create(context: Context, name: String = OpenScannerDatabase.NAME): OpenScannerDatabase =
        Room.databaseBuilder<OpenScannerDatabase>(
            context = context.applicationContext,
            name = name,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()

    /** An in-memory database for tests; never used by the app. */
    fun createInMemory(context: Context): OpenScannerDatabase =
        Room.inMemoryDatabaseBuilder<OpenScannerDatabase>(context.applicationContext)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
}
