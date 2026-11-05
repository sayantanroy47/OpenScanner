// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The record of one migration import, kept on the phone until the import has finished (FR-LIB-018).
 *
 * The plan is in it, so a resumed worker does not scan the folder again, and every item carries its own progress, so a worker
 * that the system stopped continues where its last saved batch ended. The manifest is rewritten after every batch.
 *
 * @param folderAttempted true once the worker has tried to make the "<App> import" folder, so a resume does not make another.
 * @param folderId the folder the documents are put in, or null for the top level (also when the folder was not made).
 */
@Serializable
data class MigrationManifest(
    val jobId: String,
    val sourceName: String,
    val startedAtMillis: Long,
    val keepInNewFolder: Boolean,
    val plan: MigrationPlan,
    val folderAttempted: Boolean = false,
    val folderId: String? = null,
)

/**
 * Where manifests and the files an import copies live: `filesDir/migration/<job>/` (FR-LIB-018).
 *
 * Each job has a folder: `manifest.json`, `source/` for a ZIP's extracted entries, and `staging/` for the copies the importer
 * makes of each file just before it is imported. The importer deletes its copies as it goes, so `staging/` is empty between
 * batches. Writes go through a temporary file and a rename, so a killed write leaves the previous manifest, not half of one.
 */
class MigrationStore(private val root: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun jobDir(jobId: String): File = File(root, jobId)

    fun sourceDir(jobId: String): File = File(jobDir(jobId), "source")

    fun stagingDir(jobId: String): File = File(jobDir(jobId), "staging")

    /** The manifest of [jobId], or null when there is none or it cannot be read. */
    fun read(jobId: String): MigrationManifest? {
        val file = File(jobDir(jobId), MANIFEST)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<MigrationManifest>(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /** Writes [manifest] in place of the one it replaces, atomically. */
    fun write(manifest: MigrationManifest) {
        val dir = jobDir(manifest.jobId).apply { mkdirs() }
        val target = File(dir, MANIFEST)
        val temp = File(dir, "$MANIFEST.tmp")
        // Synced before the rename: a rename that reaches the disk ahead of its bytes would leave an empty manifest after a power cut.
        temp.outputStream().use { output ->
            output.write(json.encodeToString(MigrationManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            output.flush()
            output.fd.sync()
        }
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                error("manifest could not be written")
            }
        }
    }

    /** The ids of every job with a manifest on the phone: running, queued or stopped. */
    fun jobIds(): List<String> = root.listFiles().orEmpty().filter { File(it, MANIFEST).isFile }.map { it.name }

    /** Removes everything one job left, its manifest and its files. */
    fun delete(jobId: String) {
        jobDir(jobId).deleteRecursively()
    }

    /**
     * Removes the folders of scans that were never started: a job with no manifest has nothing to resume. A job that is queued or
     * running has one, so it is never swept, and [keep] is always left alone. Called before a new scan begins.
     */
    fun sweep(keep: String?) {
        root.listFiles().orEmpty()
            .filter { it.isDirectory && it.name != keep && !File(it, MANIFEST).isFile }
            .forEach { it.deleteRecursively() }
    }

    /**
     * Removes the folders of scans that were looked through and then abandoned: no manifest, and untouched for
     * [STALE_MILLIS]. A scan
     * that is still being extracted is younger than that, so it is left alone. Called when a migration screen opens, so a ZIP the
     * person looked at and left does not stay on the phone until the next scan of any source.
     */
    fun sweepStale(now: Long) {
        root.listFiles().orEmpty()
            .filter { it.isDirectory && !File(it, MANIFEST).isFile && now - lastActivity(it) > STALE_MILLIS }
            .forEach { it.deleteRecursively() }
    }

    /**
     * When something under [jobDir] last changed: the newest time of any file or folder in it. A folder's own time moves only when an
     * entry is added to or removed from that folder, so an extraction writing into `source/` would otherwise look abandoned (A11b-031).
     */
    private fun lastActivity(jobDir: File): Long =
        jobDir.walkTopDown().maxOfOrNull { it.lastModified() } ?: jobDir.lastModified()

    /**
     * Asks the import [jobId] to stop at its next batch (A11a-011). Its manifest and copies stay, so it can be resumed. Nothing
     * happens for a job with no manifest: it has already finished or been discarded.
     */
    fun requestStop(jobId: String) {
        val dir = jobDir(jobId)
        if (File(dir, MANIFEST).isFile) File(dir, STOP_REQUEST).createNewFile()
    }

    /** True when the person asked the import [jobId] to stop and it has not been resumed since. */
    fun stopRequested(jobId: String): Boolean = File(jobDir(jobId), STOP_REQUEST).isFile

    /** Clears a stop request, so a resumed import runs to the end unless it is asked to stop again. */
    fun clearStopRequest(jobId: String) {
        File(jobDir(jobId), STOP_REQUEST).delete()
    }

    companion object {
        private const val MANIFEST = "manifest.json"

        /** The file that asks a running import to stop; see [requestStop]. */
        private const val STOP_REQUEST = "stop-requested"

        /** How long a scan that was never started may sit on the phone. */
        const val STALE_MILLIS = 60L * 60 * 1000
    }
}

/**
 * The bookkeeping a manifest answers: what is left, how far along it is, and what the library should hold once it is done.
 * Pure, so the rules a resume depends on are tested without a phone.
 */
object MigrationLedger {
    /** The items not yet done, in the order they are imported. */
    fun remaining(manifest: MigrationManifest): List<MigrationItem> = manifest.plan.items.filter { it.state != ItemState.DONE }

    /** True when every item is done. */
    fun isFinished(manifest: MigrationManifest): Boolean = manifest.plan.items.all { it.state == ItemState.DONE }

    /** The number of files finished, of all the files in the plan: a done item counts all of its files. */
    fun filesDone(manifest: MigrationManifest): Int = manifest.plan.items.sumOf { item ->
        if (item.state == ItemState.DONE) item.files.size else item.filesDone
    }

    /** The number of files in the plan. */
    fun filesTotal(manifest: MigrationManifest): Int = manifest.plan.items.sumOf { it.files.size }

    /** The manifest with [item] replacing the item of the same id. */
    fun replace(manifest: MigrationManifest, item: MigrationItem): MigrationManifest = manifest.copy(
        plan = manifest.plan.copy(items = manifest.plan.items.map { if (it.id == item.id) item else it }),
    )

    /** Every document the import made, once each, in the order the items were imported. */
    fun documentIds(manifest: MigrationManifest): List<String> =
        manifest.plan.items.flatMap { it.documentIds }.distinct()

    /** The name of every file that could not be imported: the scanner's skips, then the items' failures. */
    fun skippedNames(manifest: MigrationManifest): List<String> =
        manifest.plan.skipped.map { it.name } + manifest.plan.items.flatMap { it.failed }
}
