// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `manifest.json`, the last entry of a backup's ZIP (FR-SND-013).
 *
 * It is written last because every file's SHA-256 is computed while the file is written: hashing first and writing second would
 * read the library twice, and a scan finishing in between would make a backup that fails its own check.
 */
@Serializable
data class BackupManifest(
    /** The payload's own version, separate from the header's; [BackupArchive.MANIFEST_FORMAT]. */
    val format: Int,
    /** The Room schema the database was at (`OpenScannerDatabase.VERSION`, also the file's `user_version`). */
    val schemaVersion: Int,
    val appVersionName: String,
    val appVersionCode: Long,
    /** When the backup was made, in epoch milliseconds. */
    val createdAt: Long,
    /** The documents not in the trash, and every page, when the backup was made. What the restore screen shows. */
    val documents: Long,
    val pages: Long,
    /**
     * The absolute path of the app's files directory on the phone that made the backup. The database stores absolute paths to
     * page files, so a restore under another path (another user, a work profile, a debug build) rebases them.
     */
    val filesRoot: String,
    /** Every entry before this one: the database and each library file. */
    val entries: List<ManifestEntry>,
    /**
     * What the backup holds besides the library (format 2, R12b-010): [BackupArchive.PART_SETTINGS], [BackupArchive.PART_SIGNATURES],
     * [BackupArchive.PART_BARCODES]. Empty for a format 1 backup, which holds none of them; the restore preview says which come back.
     */
    val parts: List<String> = emptyList(),
) {
    /** The bytes the restore will write: what the free-space check is about. */
    val totalBytes: Long get() = entries.sumOf { it.size }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

/** One file in the backup: its path inside the ZIP, its size and its SHA-256 (lower-case hex). */
@Serializable
data class ManifestEntry(
    val path: String,
    val size: Long,
    val sha256: String,
)
