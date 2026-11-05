// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import android.os.Build
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteException
import app.openscanner.core.database.OpenScannerDatabase
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.io.File

/** How many documents and pages the library holds, for the manifest and the restore screen. */
data class LibraryCounts(val documents: Long, val pages: Long)

/**
 * What a backup is made from (FR-SND-013): a consistent copy of the database, the counts, and where the library's files are.
 *
 * An interface so [BackupMaker] is tested without Room. [RoomLibrarySource] is the app's.
 */
interface LibrarySource {
    /** The app's `files` directory; the library is its [BackupArchive.LIBRARY_DIRS]. */
    val filesRoot: File

    /** The schema version this build's database is at, and the newest a restore accepts. */
    val schemaVersion: Int

    /** The app's version, for the manifest. */
    fun appVersion(): Pair<String, Long>

    /** Writes one consistent copy of the database to [target], which must not exist. */
    suspend fun copyDatabase(target: File)

    suspend fun counts(): LibraryCounts

    /** The id of every document row, trashed or not: what a restore would replace (A11a-010). */
    suspend fun documentIds(): Set<String>
}

/**
 * The library as Room holds it.
 *
 * The copy is SQLite's `VACUUM INTO`: one statement that reads the database in a single read transaction and writes a new,
 * compacted file with no WAL beside it. It sees the committed state as of its start, whatever writers do meanwhile, so the
 * backup is never half of one change and half of another. Copying the `.db` file by hand would need the WAL checkpointed and
 * every writer stopped while it ran.
 */
@ContributesBinding(AppScope::class, binding = binding<LibrarySource>())
@SingleIn(AppScope::class)
@Inject
class RoomLibrarySource(
    private val context: Context,
    private val database: OpenScannerDatabase,
) : LibrarySource {
    override val filesRoot: File get() = context.filesDir

    override val schemaVersion: Int get() = OpenScannerDatabase.VERSION

    override fun appVersion(): Pair<String, Long> {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            ?: return "" to 0L
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return (info.versionName ?: "") to code
    }

    override suspend fun copyDatabase(target: File) {
        target.parentFile?.mkdirs()
        target.delete()
        // A reader connection, outside any transaction (VACUUM cannot run inside one). VACUUM INTO reads one consistent snapshot of
        // the committed state, so the writer lock is free while it runs: scans, edits and OCR writes are not held up behind a large
        // library (A11b-019). Where the reader refuses the statement, the writer makes the copy as it did before, and the partial
        // file the refusal may have left is removed first.
        try {
            database.useReaderConnection { connection ->
                connection.usePrepared("VACUUM INTO ?") { statement ->
                    statement.bindText(1, target.absolutePath)
                    statement.step()
                }
            }
        } catch (refused: SQLiteException) {
            target.delete()
            database.useWriterConnection { connection ->
                connection.usePrepared("VACUUM INTO ?") { statement ->
                    statement.bindText(1, target.absolutePath)
                    statement.step()
                }
            }
        }
    }

    override suspend fun counts(): LibraryCounts = database.useReaderConnection { connection ->
        val documents = connection.usePrepared("SELECT COUNT(*) FROM document WHERE trashedAt IS NULL") { statement ->
            if (statement.step()) statement.getLong(0) else 0L
        }
        val pages = connection.usePrepared("SELECT COUNT(*) FROM page") { statement ->
            if (statement.step()) statement.getLong(0) else 0L
        }
        LibraryCounts(documents, pages)
    }

    override suspend fun documentIds(): Set<String> = database.useReaderConnection { connection ->
        connection.usePrepared("SELECT id FROM document") { statement ->
            val ids = HashSet<String>()
            while (statement.step()) ids += statement.getText(0)
            ids
        }
    }
}
