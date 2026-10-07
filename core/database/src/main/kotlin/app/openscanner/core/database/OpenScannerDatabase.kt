package app.openscanner.core.database

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * The single app database (IMPLEMENTATION PLAN 3.6).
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
         * Schema version 1. Every later change lands as a migration with a test beside it
         * (IMPLEMENTATION_PLAN Phase 2: exported schemas and migration tests from the first version).
         */
        /**
         * Schema version 2.
         *
         * Version 2 adds the two search indexes (Phase 10). The migration is written by hand rather
         * than auto-migrated, because an FTS5 virtual table is not something Room can infer: its
         * `CREATE VIRTUAL TABLE` statement names the tokenizer, and getting that wrong would produce an
         * index that silently matches nothing.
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