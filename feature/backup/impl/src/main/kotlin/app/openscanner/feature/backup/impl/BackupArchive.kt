// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What the manifest says about the library, besides its files: who made the backup, when, and how much is in it. */
data class BackupMeta(
    val schemaVersion: Int,
    val appVersionName: String,
    val appVersionCode: Long,
    val createdAt: Long,
    val documents: Long,
    val pages: Long,
)

/**
 * The `.osbackup` payload: a ZIP of the database, the library's files and `manifest.json`, sealed by [SegmentEncryptingOutputStream]
 * (FR-SND-013, M7 D7). Both directions stream: a file is read once, in 64 KiB pieces, and nothing holds the library in memory.
 *
 * ```
 * db/openscanner.db        the database, as `VACUUM INTO` wrote it: one consistent file, no WAL
 * files/docs/...           every file under the app's `files/docs`, the library's pages, PDFs, versions, notes and evidence
 * manifest.json            last: format, schema, app version, time, counts, and every entry's size and SHA-256
 * ```
 *
 * Caches outside `files/docs` (exports, renders in `cache/`), language packs, imports in progress, settings and every secret are
 * not in a backup. Keystore-bound secrets could not be opened on another phone anyway.
 */
object BackupArchive {
    const val MANIFEST = "manifest.json"
    const val DATABASE_ENTRY = "db/openscanner.db"
    const val FILES_PREFIX = "files/"
    const val MANIFEST_FORMAT = 1

    /** The directories under `files/` that are the library. Everything else there is a cache, a pack or work in progress. */
    val LIBRARY_DIRS: List<String> = listOf("docs")

    /** A manifest larger than this is refused rather than read into memory: 64 MiB is several hundred thousand files. */
    private const val MAX_MANIFEST_BYTES = 64L shl 20
    private const val BUFFER = 64 * 1024

    /** Bytes 60 to 63 of an SQLite file hold `PRAGMA user_version`, which Room sets to the schema version. */
    private const val USER_VERSION_OFFSET = 60
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /** The library files under [filesRoot], in a stable order. Files being written (`*.tmp`, `*.work`) are left out. */
    fun libraryFiles(filesRoot: File): List<File> = LIBRARY_DIRS.flatMap { dir ->
        File(filesRoot, dir).walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".tmp") && !it.name.endsWith(".work") }
            .sortedBy { it.relativeTo(filesRoot).invariantSeparatorsPath }
            .toList()
    }

    /** The bytes [write] will read: the database and the library files. For the progress bar and the free-space check. */
    fun sizeOf(database: File, filesRoot: File): Long = database.length() + libraryFiles(filesRoot).sumOf { it.length() }

    /**
     * Writes a sealed backup of [database] and [filesRoot]'s library into [out], and closes it.
     *
     * @param database a consistent copy of the database (`VACUUM INTO`), not the live file.
     * @param onProgress told the bytes read so far and the total, after each piece.
     * @return the manifest that was written.
     */
    fun write(
        out: OutputStream,
        passphrase: CharArray,
        database: File,
        filesRoot: File,
        meta: BackupMeta,
        iterations: Int = BackupHeader.ITERATIONS,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): BackupManifest {
        val (header, keys) = BackupKeys.create(passphrase, iterations)
        val files = libraryFiles(filesRoot)
        val total = database.length() + files.sumOf { it.length() }
        var done = 0L
        val entries = mutableListOf<ManifestEntry>()
        ZipOutputStream(SegmentEncryptingOutputStream(out, header, keys.encryption)).use { zip ->
            fun add(path: String, file: File, level: Int) {
                zip.setLevel(level)
                zip.putNextEntry(ZipEntry(path))
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(BUFFER)
                file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        zip.write(buffer, 0, n)
                        size += n
                        done += n
                        onProgress(done, total)
                    }
                }
                zip.closeEntry()
                entries += ManifestEntry(path, size, digest.digest().toHex())
            }
            add(DATABASE_ENTRY, database, Deflater.DEFAULT_COMPRESSION)
            // Pages are JPEG and WebP, which do not shrink: the fastest level spends no time trying.
            files.forEach { file -> add(FILES_PREFIX + file.relativeTo(filesRoot).invariantSeparatorsPath, file, Deflater.BEST_SPEED) }
            val manifest = BackupManifest(
                format = MANIFEST_FORMAT,
                schemaVersion = meta.schemaVersion,
                appVersionName = meta.appVersionName,
                appVersionCode = meta.appVersionCode,
                createdAt = meta.createdAt,
                documents = meta.documents,
                pages = meta.pages,
                filesRoot = filesRoot.absolutePath,
                entries = entries.toList(),
            )
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(BackupManifest.json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            return manifest
        }
    }

    /**
     * Opens a backup from [input] into [staging] and checks all of it, and closes [input].
     *
     * [staging] is emptied first. On return it holds `db/openscanner.db` and `files/...` exactly as the manifest lists them, every
     * size and SHA-256 checked; on a throw it holds whatever was written so far, and the caller deletes it.
     *
     * @param maxSchemaVersion this app's schema version: a backup of a newer one is refused, an older one migrates when opened.
     * @param onProgress told the plaintext bytes staged so far.
     * @throws BackupException for every way a backup can fail, each with its own [BackupError].
     */
    fun read(
        input: InputStream,
        passphrase: CharArray,
        staging: File,
        maxSchemaVersion: Int,
        onProgress: (done: Long) -> Unit = {},
    ): BackupManifest {
        staging.deleteRecursively()
        staging.mkdirs()
        val root = staging.canonicalFile
        val source = BufferedInputStream(input, BUFFER)
        source.use {
            val header = BackupHeader.read(source)
            val keys = BackupKeys.open(passphrase, header)
            val plain = SegmentDecryptingInputStream(source, header, keys.encryption)
            val staged = mutableMapOf<String, ManifestEntry>()
            var manifest: BackupManifest? = null
            var done = 0L
            try {
                val zip = ZipInputStream(plain)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (name in staged || (name == MANIFEST && manifest != null)) throw BackupException(BackupError.VERIFY_FAILED)
                    if (name == MANIFEST) {
                        manifest = parseManifest(zip)
                        continue
                    }
                    if (!isSafePath(name)) throw BackupException(BackupError.VERIFY_FAILED)
                    val target = File(root, name).canonicalFile
                    if (!target.path.startsWith(root.path + File.separator)) throw BackupException(BackupError.VERIFY_FAILED)
                    target.parentFile?.mkdirs()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    val buffer = ByteArray(BUFFER)
                    target.outputStream().use { output ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            size += n
                            done += n
                            onProgress(done)
                        }
                    }
                    staged[name] = ManifestEntry(name, size, digest.digest().toHex())
                    // A newer schema is refused as soon as the database is in, not after the whole library has been staged.
                    if (name == DATABASE_ENTRY && schemaOf(target) > maxSchemaVersion) throw BackupException(BackupError.NEWER_SCHEMA)
                }
                // The ZIP ends at its central directory, before the cipher's last segment has been checked: read to the end, so a
                // cut or altered tail is found.
                val rest = ByteArray(BUFFER)
                while (plain.read(rest) >= 0) Unit
            } catch (failure: BackupException) {
                throw failure
            } catch (_: ZipException) {
                throw BackupException(BackupError.CORRUPT)
            }
            val found = manifest ?: throw BackupException(BackupError.VERIFY_FAILED)
            if (found.format > MANIFEST_FORMAT) throw BackupException(BackupError.UNSUPPORTED_FORMAT)
            if (found.schemaVersion > maxSchemaVersion) throw BackupException(BackupError.NEWER_SCHEMA)
            validate(found, staged.values.toList(), File(root, DATABASE_ENTRY))
            return found
        }
    }

    /**
     * Checks [manifest] against what was [staged]: the same paths, no more and no fewer, each with the same size and SHA-256; one
     * database, whose `user_version` is the manifest's schema.
     */
    fun validate(manifest: BackupManifest, staged: List<ManifestEntry>, database: File) {
        val listed = manifest.entries.associateBy { it.path }
        if (listed.size != manifest.entries.size) throw BackupException(BackupError.VERIFY_FAILED)
        if (DATABASE_ENTRY !in listed) throw BackupException(BackupError.VERIFY_FAILED)
        if (staged.associateBy { it.path } != listed) throw BackupException(BackupError.VERIFY_FAILED)
        if (schemaOf(database) != manifest.schemaVersion) throw BackupException(BackupError.VERIFY_FAILED)
    }

    /** The `user_version` in an SQLite file's header, or -1 when the file is not an SQLite database. */
    fun schemaOf(database: File): Int {
        if (!database.isFile || database.length() < USER_VERSION_OFFSET + 4) return -1
        val head = ByteArray(USER_VERSION_OFFSET + 4)
        database.inputStream().use { input ->
            var read = 0
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n < 0) return -1
                read += n
            }
        }
        if (!head.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) return -1
        return ((head[60].toInt() and 0xFF) shl 24) or
            ((head[61].toInt() and 0xFF) shl 16) or
            ((head[62].toInt() and 0xFF) shl 8) or
            (head[63].toInt() and 0xFF)
    }

    /** A relative path under `db/` or `files/`, with no empty, `.` or `..` segment and no backslash. */
    fun isSafePath(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return false
        if (name != DATABASE_ENTRY && !name.startsWith(FILES_PREFIX)) return false
        return name.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    private fun parseManifest(zip: InputStream): BackupManifest {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            bytes.write(buffer, 0, n)
            if (bytes.size() > MAX_MANIFEST_BYTES) throw BackupException(BackupError.VERIFY_FAILED)
        }
        return runCatching {
            BackupManifest.json.decodeFromString(BackupManifest.serializer(), bytes.toString(Charsets.UTF_8.name()))
        }.getOrElse { throw BackupException(BackupError.VERIFY_FAILED) }
    }
}

/** Lower-case hex, as the manifest and `sha256Hex` write it. */
internal fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    forEach { byte ->
        val value = byte.toInt() and 0xFF
        out.append(digits[value ushr 4]).append(digits[value and 0x0F])
    }
    return out.toString()
}
