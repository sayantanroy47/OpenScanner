// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import androidx.room3.useReaderConnection
import app.openscanner.core.database.OpenScannerDatabase
import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Where a restore lives on disk: the live library, and the restore's own directory beside it (FR-SND-013).
 *
 * ```
 * databases/openscanner.db (+ -wal, -shm, -journal)   the live database
 * files/docs/                                          the live library files
 * no_backup/restore/staging/db/openscanner.db          the decrypted, checked backup
 * no_backup/restore/staging/files/docs/
 * no_backup/restore/rollback/db/...                    the library it replaced, until a start succeeds
 * no_backup/restore/rollback/files/docs/
 * no_backup/restore/state.properties                   which step the swap is at
 * no_backup/restore/outcome.properties                 what the last restore came to, for Settings
 * no_backup/restore/trash/                             trees the swap put aside, deleted later off the main thread
 * no_backup/restore/sealing/                           a format 2 backup's opened signature pictures, until they are sealed
 *                                                      under this phone's key at start-up ([RestoredSecrets])
 * files/datastore/settings/<name>.json                 the settings a format 2 backup brings ([BackupArchive.SETTINGS_STORES])
 * ```
 *
 * `no_backup` keeps all of it out of Android's own cloud backup. Every directory is on the app's data volume, so each move is a
 * rename: atomic, and as fast for a 5 GB library as for one page.
 */
class RestoreLayout(
    val database: File,
    val filesRoot: File,
    val restoreRoot: File,
) {
    val staging: File get() = File(restoreRoot, "staging")
    val stagedDatabase: File get() = File(staging, BackupArchive.DATABASE_ENTRY)
    val stagedFiles: File get() = File(staging, BackupArchive.FILES_PREFIX.trimEnd('/'))
    val rollback: File get() = File(restoreRoot, "rollback")
    val state: File get() = File(restoreRoot, "state.properties")
    val outcome: File get() = File(restoreRoot, "outcome.properties")
    val trash: File get() = File(restoreRoot, "trash")

    /** The staged backup's opened rows to seal again (R12b-010): its signature pictures, and a mark that barcodes need sealing. */
    val stagedSealed: File get() = File(staging, BackupArchive.FILES_PREFIX + ".backup")

    /** Where [stagedSealed] waits after the swap, until [RestoredSecrets] has sealed it. */
    val sealing: File get() = File(restoreRoot, "sealing")

    /** The live settings files, and the staged ones a format 2 backup brought. */
    val settings: File get() = File(filesRoot, BackupArchive.SETTINGS_DIR)
    val stagedSettings: File get() = File(staging, BackupArchive.FILES_PREFIX + BackupArchive.SETTINGS_DIR)

    /** The settings files the swap replaced, kept with the rollback, and the list of the names it replaced. */
    val rollbackSettings: File get() = File(rollback, "settings")
    val replacedSettings: File get() = File(rollback, "settings-replaced.txt")

    /** The database and the files SQLite keeps beside it. A WAL left behind would be replayed into the restored database. */
    fun databaseFiles(base: File = database): List<File> =
        listOf(base, File(base.path + "-wal"), File(base.path + "-shm"), File(base.path + "-journal"))
}

/** What a start did about a restore. */
enum class RestoreOutcome {
    /** Nothing was waiting. */
    NONE,

    /** The staged library is now the library. The one it replaced is kept until [RestoreSwap.clearRollback]. */
    APPLIED,

    /** The swap could not be completed, and the library is as it was. */
    FAILED,

    /** The restored library did not start twice in a row, so the one it replaced was put back. */
    ROLLED_BACK,
}

/**
 * The swap itself, on plain files, so it is tested on a temporary directory (FR-SND-013).
 *
 * It is a small journal: the state file names the step, each step is written before it starts, and each step can be run again
 * after a crash, because a move only moves what is still at its source. The steps are:
 *
 * 1. `PENDING` - staged and checked; the person confirmed.
 * 2. `MOVING_OLD` - the live database (with its WAL and SHM) and `files/docs` go to `rollback/`.
 * 3. `MOVING_NEW` - the staged database and files go where the live ones were.
 * 4. `SWAPPED` - done; the staging directory is deleted. The rollback is kept, and every start until [clearRollback] counts
 *    as an attempt. After [MAX_UNCONFIRMED_STARTS] starts that never confirmed, the old library is put back.
 *
 * A failure in step 2 or 3 puts back what was moved and ends with [RestoreOutcome.FAILED].
 */
class RestoreSwap(private val layout: RestoreLayout) {
    /** Records that the staged library should replace the live one at the next start. */
    fun markPending() {
        check(layout.stagedDatabase.isFile) { "nothing is staged" }
        writeState(PHASE_PENDING, attempts = 0)
    }

    /** True while a restore is staged and confirmed but not yet applied. */
    fun isPending(): Boolean = readState()?.first == PHASE_PENDING

    /** Deletes a staged restore that the person did not confirm. */
    fun discardStaging() {
        if (readState()?.first == PHASE_PENDING) layout.state.delete()
        layout.staging.deleteRecursively()
    }

    /** Runs whatever step the journal is at. Must be called before anything opens the database. */
    fun applyIfAny(): RestoreOutcome {
        // No journal means nothing was confirmed. A staged library still here is a restore the process died in before the person
        // confirmed it: its decrypted copy of the backup is put aside now, rather than kept in no_backup until the next restore.
        val (phase, attempts) = readState() ?: run {
            discard(layout.staging)
            return RestoreOutcome.NONE
        }
        return when (phase) {
            PHASE_PENDING -> {
                if (!layout.stagedDatabase.isFile) return finish(RestoreOutcome.FAILED)
                discard(layout.rollback)
                writeState(PHASE_MOVING_OLD, 0)
                swap()
            }

            PHASE_MOVING_OLD, PHASE_MOVING_NEW -> {
                swap()
            }

            PHASE_SWAPPED -> {
                // The stored count is the starts before this one that never confirmed. This start is counted with it. Once
                // MAX_UNCONFIRMED_STARTS of them have not confirmed, the next start puts the old library back.
                if (attempts >= MAX_UNCONFIRMED_STARTS) {
                    runCatching { putBack() }
                    finish(RestoreOutcome.ROLLED_BACK)
                } else {
                    writeState(PHASE_SWAPPED, attempts + 1)
                    RestoreOutcome.NONE
                }
            }

            else -> {
                finish(RestoreOutcome.FAILED)
            }
        }
    }

    /**
     * Forgets the library the restore replaced. Called once the restored database has opened, which is what "the next successful
     * start" means. Does nothing when no swap is waiting to be confirmed.
     */
    fun clearRollback() {
        if (readState()?.first != PHASE_SWAPPED) return
        // A rename, not a delete in place: a delete that stopped part way would leave half the old library where a later put-back
        // could find it. The trash is emptied off the main thread at the next start.
        discard(layout.rollback)
        layout.state.delete()
    }

    /** What the last restore came to, and when, or null when none has run on this install. */
    fun lastOutcome(): Pair<RestoreOutcome, Long>? {
        if (!layout.outcome.isFile) return null
        val properties = Properties()
        runCatching { layout.outcome.inputStream().use(properties::load) }.getOrNull() ?: return null
        val outcome = RestoreOutcome.entries.firstOrNull { it.name == properties.getProperty(KEY_OUTCOME) } ?: return null
        return outcome to (properties.getProperty(KEY_AT)?.toLongOrNull() ?: 0L)
    }

    private fun swap(): RestoreOutcome = try {
        if (readState()?.first == PHASE_MOVING_OLD) {
            moveOld()
            writeState(PHASE_MOVING_NEW, 0)
        }
        moveNew()
        discard(layout.staging)
        writeState(PHASE_SWAPPED, 0)
        // The swap is done and journaled. Failing to write the note of it must not put the old library back: the restore stands,
        // and only the Settings notice is lost.
        runCatching { recordOutcome(RestoreOutcome.APPLIED) }
        RestoreOutcome.APPLIED
    } catch (failure: IOException) {
        runCatching { putBack() }
        discard(layout.staging)
        finish(RestoreOutcome.FAILED)
    }

    private fun moveOld() {
        val rollbackDb = File(layout.rollback, "db")
        layout.databaseFiles().forEach { file -> move(file, File(rollbackDb, file.name)) }
        BackupArchive.LIBRARY_DIRS.forEach { dir ->
            move(File(layout.filesRoot, dir), File(File(layout.rollback, "files"), dir))
        }
        // The settings the backup brings replace these ones; the names are written first, so a put-back also removes a settings file
        // this phone did not have before (R12b-010). Written whole each run, so a run again after a crash writes the same list.
        val names = stagedSettingsNames()
        if (names.isNotEmpty()) {
            layout.rollback.mkdirs()
            writeLines(layout.replacedSettings, names)
            names.forEach { name -> move(File(layout.settings, "$name.json"), File(layout.rollbackSettings, "$name.json")) }
        }
    }

    /** The settings the staged backup brings: only the stores a backup may carry, whatever else it holds (R12b-010). */
    private fun stagedSettingsNames(): List<String> =
        BackupArchive.SETTINGS_STORES.sorted().filter { File(layout.stagedSettings, "$it.json").isFile }

    private fun moveNew() {
        // Whatever SQLite left beside the database is from the old one, and would be replayed into the new one.
        if (layout.stagedDatabase.isFile) {
            layout.databaseFiles().forEach { it.delete() }
            move(layout.stagedDatabase, layout.database)
        }
        BackupArchive.LIBRARY_DIRS.forEach { dir ->
            val staged = File(layout.stagedFiles, dir)
            val live = File(layout.filesRoot, dir)
            if (staged.exists()) {
                discard(live)
                move(staged, live)
            }
        }
        stagedSettingsNames().forEach { name -> move(File(layout.stagedSettings, "$name.json"), File(layout.settings, "$name.json")) }
        // The opened rows wait outside the staging, which is deleted next, until they are sealed under this phone's key.
        if (layout.stagedSealed.exists()) move(layout.stagedSealed, layout.sealing)
    }

    /** Puts the rollback back in place of whatever is live now. */
    private fun putBack() {
        val rollbackDb = File(layout.rollback, "db")
        if (File(rollbackDb, layout.database.name).isFile) {
            layout.databaseFiles().forEach { it.delete() }
            layout.databaseFiles().forEach { file -> move(File(rollbackDb, file.name), file) }
        }
        BackupArchive.LIBRARY_DIRS.forEach { dir ->
            val kept = File(File(layout.rollback, "files"), dir)
            val live = File(layout.filesRoot, dir)
            if (kept.exists()) {
                discard(live)
                move(kept, live)
            }
        }
        // Each settings file the restore replaced goes back; one this phone did not have is removed, so its defaults stand again.
        readLines(layout.replacedSettings).filter { it in BackupArchive.SETTINGS_STORES }.forEach { name ->
            val live = File(layout.settings, "$name.json")
            val kept = File(layout.rollbackSettings, "$name.json")
            discard(live)
            if (kept.exists()) move(kept, live)
        }
        discard(layout.rollback)
    }

    private fun writeLines(target: File, lines: List<String>) {
        val temporary = File(target.path + ".tmp")
        temporary.outputStream().use { output ->
            output.write(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
            output.flush()
            output.fd.sync()
        }
        if (!temporary.renameTo(target)) {
            target.delete()
            if (!temporary.renameTo(target)) throw IOException("Could not write ${target.name}")
        }
    }

    private fun readLines(source: File): List<String> =
        if (source.isFile) source.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() } else emptyList()

    /**
     * Puts [target] out of the way at once, by a rename into the trash. This runs in `Application.onCreate`, on the main thread,
     * before any activity: deleting a whole library there could take long enough to be killed as not responding. A rename that
     * fails deletes in place, as before.
     */
    private fun discard(target: File) {
        if (!target.exists()) return
        layout.trash.mkdirs()
        val aside = File(layout.trash, "${target.name}-${System.nanoTime()}")
        if (!target.renameTo(aside)) target.deleteRecursively()
    }

    /** Deletes what the swap put aside. Slow for a whole library, so it is called from a background thread after start-up. */
    fun emptyTrash() {
        layout.trash.deleteRecursively()
    }

    /** Renames [from] to [to] when [from] exists; a source already gone was moved by an earlier run. */
    private fun move(from: File, to: File) {
        if (!from.exists()) return
        to.parentFile?.mkdirs()
        discard(to)
        if (!from.renameTo(to)) throw IOException("Could not move ${from.name}")
    }

    private fun finish(outcome: RestoreOutcome): RestoreOutcome {
        layout.state.delete()
        recordOutcome(outcome)
        return outcome
    }

    private fun recordOutcome(outcome: RestoreOutcome) {
        val properties = Properties()
        properties.setProperty(KEY_OUTCOME, outcome.name)
        properties.setProperty(KEY_AT, System.currentTimeMillis().toString())
        writeProperties(layout.outcome, properties)
    }

    private fun readState(): Pair<String, Int>? {
        if (!layout.state.isFile) return null
        val properties = Properties()
        runCatching { layout.state.inputStream().use(properties::load) }.getOrNull() ?: return PHASE_UNKNOWN to 0
        val phase = properties.getProperty(KEY_PHASE) ?: PHASE_UNKNOWN
        return phase to (properties.getProperty(KEY_ATTEMPTS)?.toIntOrNull() ?: 0)
    }

    private fun writeState(phase: String, attempts: Int) {
        val properties = Properties()
        properties.setProperty(KEY_PHASE, phase)
        properties.setProperty(KEY_ATTEMPTS, attempts.toString())
        writeProperties(layout.state, properties)
    }

    /** Written to a temporary file and renamed, so a crash leaves the old state or the new one, never half of one. */
    private fun writeProperties(target: File, properties: Properties) {
        target.parentFile?.mkdirs()
        val temporary = File(target.path + ".tmp")
        temporary.outputStream().use { output ->
            properties.store(output, null)
            output.flush()
            output.fd.sync()
        }
        if (!temporary.renameTo(target)) {
            target.delete()
            if (!temporary.renameTo(target)) throw IOException("Could not write ${target.name}")
        }
    }

    companion object {
        /** Starts that may pass without the restored database confirming it opened, before the old library is put back. */
        const val MAX_UNCONFIRMED_STARTS = 2

        private const val PHASE_PENDING = "PENDING"
        private const val PHASE_MOVING_OLD = "MOVING_OLD"
        private const val PHASE_MOVING_NEW = "MOVING_NEW"
        private const val PHASE_SWAPPED = "SWAPPED"
        private const val PHASE_UNKNOWN = "UNKNOWN"
        private const val KEY_PHASE = "phase"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_OUTCOME = "outcome"
        private const val KEY_AT = "at"
    }
}

/**
 * The app's entry points to a restore (FR-SND-013), for the application class.
 *
 * [applyIfAny] must run before anything can open the database: the Room instance and every repository hold handles and caches
 * of the library they opened, and replacing its files under a live process would mix the two libraries. That is also why a
 * restore ends by restarting the process instead of swapping in place.
 */
object PendingRestore {
    /**
     * Swaps a confirmed, staged restore into place, or finishes or rolls back one a crash interrupted. Then the opened rows a format 2
     * backup brought are sealed under this phone's key, before anything else opens the key or the database (R12b-010).
     */
    fun applyIfAny(context: Context): RestoreOutcome {
        val outcome = runCatching { swapFor(context).applyIfAny() }.getOrDefault(RestoreOutcome.FAILED)
        runCatching { RestoredSecrets.finish(layoutFor(context), outcome, KeystoreSealedContent(context)) }
        return outcome
    }

    /** Forgets the library a restore replaced. See [confirmStarted], which is what the app calls. */
    fun clearRollback(context: Context) {
        runCatching { swapFor(context).clearRollback() }
    }

    /**
     * Opens the database with one query (which runs any migration an older backup needs) and, when that works, clears the
     * rollback: the restored library has started. Call from a background coroutine after the application has started. Without a
     * restore waiting for confirmation it returns at once and [database] is not called, so the cold start opens nothing.
     */
    suspend fun confirmStarted(context: Context, database: () -> OpenScannerDatabase) {
        // What the swap put aside at this start, or at an earlier one, is deleted here, off the main thread.
        runCatching { swapFor(context).emptyTrash() }
        // A snapshot a backup left when its process died is the library's text in clear. No backup can be running yet in a new
        // process, so the leftover is removed; the next backup would replace it anyway.
        runCatching { File(File(context.cacheDir, "backup"), "snapshot.db").delete() }
        if (!layoutFor(context).state.isFile) return
        database().useReaderConnection { connection ->
            connection.usePrepared("SELECT COUNT(*) FROM document") { statement -> statement.step() }
        }
        clearRollback(context)
    }

    /** The last restore's outcome on this install, or null. */
    fun lastOutcome(context: Context): Pair<RestoreOutcome, Long>? = runCatching { swapFor(context).lastOutcome() }.getOrNull()

    fun layoutFor(context: Context): RestoreLayout = RestoreLayout(
        database = context.getDatabasePath(OpenScannerDatabase.NAME),
        filesRoot = context.filesDir,
        restoreRoot = File(context.noBackupFilesDir, "restore"),
    )

    fun swapFor(context: Context): RestoreSwap = RestoreSwap(layoutFor(context))
}

/**
 * Seals again, under this phone's Keystore key, what a format 2 backup carried opened (R12b-010): each signature picture goes into
 * the secret store under its entry's id, and each barcode row's text is sealed for its row. An entry whose picture cannot be sealed
 * goes, so no signature is listed without its picture. The opened pictures are then deleted.
 *
 * Runs at start-up from [PendingRestore.applyIfAny], before the app's secret store, its key or Room is opened, so nothing else writes
 * the store or the database meanwhile. Run again at a later start when a crash stopped it: putting a picture is idempotent, and a row
 * already sealed is left as it is. A restore that failed or was rolled back has nothing to seal; its opened pictures are deleted.
 */
object RestoredSecrets {
    fun finish(layout: RestoreLayout, outcome: RestoreOutcome, content: SealedContent) {
        val sealing = layout.sealing
        if (!sealing.exists()) return
        try {
            if (outcome == RestoreOutcome.FAILED || outcome == RestoreOutcome.ROLLED_BACK || !layout.database.isFile) return
            val pictures = File(sealing, SIGNATURES).listFiles().orEmpty().filter { it.isFile && it.name.endsWith(PNG) }
            val sealed = HashSet<String>()
            for (picture in pictures) {
                val id = picture.name.removeSuffix(PNG)
                if (runCatching { content.putSignature(id, picture.readBytes()) }.isSuccess) sealed += id
            }
            val without = StagedDatabase.signatureAssetIds(layout.database).filterNot { it in sealed }
            StagedDatabase.sealRestoredRows(
                layout.database,
                isSealed = content::isBarcodeSealed,
                seal = content::sealBarcode,
                assetsWithout = without,
            )
        } finally {
            sealing.deleteRecursively()
        }
    }

    private const val SIGNATURES = "signatures"
    private const val PNG = ".png"
}
