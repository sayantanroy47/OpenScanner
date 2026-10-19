// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * What a ZIP may hold before it is refused (FR-LIB-018). A scan export is a few hundred files of a few megabytes; these limits
 * stop a ZIP bomb from filling the phone, and say so plainly rather than importing a fraction of it.
 */
data class ZipLimits(
    /** More entries than this is not an export of scans. */
    val maxEntries: Int = 20_000,
    /** The uncompressed total the ZIP may expand to: 8 GiB. */
    val maxTotalBytes: Long = 8L * 1024 * 1024 * 1024,
    /** One file may not expand beyond this: 2 GiB. */
    val maxEntryBytes: Long = 2L * 1024 * 1024 * 1024,
    /** An entry may not expand more than this many times its compressed size. */
    val maxRatio: Int = 200,
    /** The ratio is only judged for an entry that expands to at least this much, so tiny files cannot trip it. */
    val ratioFloorBytes: Long = 1L * 1024 * 1024,
)

/**
 * A file taken out of a ZIP, at [file], under the relative [path] the ZIP gave it. [modifiedMillis] is the time the ZIP records for
 * the entry, or -1 when it records none.
 */
data class ExtractedZipFile(val path: String, val file: File, val sizeBytes: Long, val modifiedMillis: Long)

/** What extracting a ZIP produced: the files written, and the names that were left out, with the reason each. */
data class ZipExtractionResult(
    val files: List<ExtractedZipFile>,
    val skipped: List<SkippedZipEntry>,
)

/** An entry left out of a ZIP, by its name and why. */
data class SkippedZipEntry(val name: String, val reason: ZipSkipReason)

enum class ZipSkipReason {
    /** Not a file kind the importer reads. */
    UNSUPPORTED,

    /** A name that would land outside the folder it is extracted to. Never written. */
    UNSAFE_PATH,
}

/** A ZIP refused for one of the [ZipLimits]. Nothing from it is imported. */
class ZipRefusedException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { TOO_MANY_ENTRIES, TOO_LARGE, RATIO_TOO_HIGH, ENTRY_TOO_LARGE }
}

/**
 * Streams a ZIP into a folder, one entry at a time, under [ZipLimits] (FR-LIB-018).
 *
 * Nothing is held in memory: each entry is copied to a file as it is read, so a ZIP of two hundred megabytes costs two hundred
 * megabytes of storage and a buffer. Two things are checked:
 *
 * - **Zip slip.** A name with a leading slash, a drive letter, a `..` segment or a NUL is refused, and so is any path that does
 *   not resolve inside the folder after normalisation. Such a name is listed as [ZipSkipReason.UNSAFE_PATH] and nothing is
 *   written for it, before any byte is copied.
 * - **Bombs.** The entry count, the running total and each entry's size are capped while the bytes are copied, so a ZIP that
 *   lies about its sizes in its headers is still stopped. The ratio check runs once an entry is copied, against the compressed
 *   size the ZIP reports; an entry without one is judged by the byte caps alone. A refused ZIP leaves its partial files for the
 *   caller to delete.
 *
 * [accept] decides which entries are wanted by their path. An entry it refuses is skipped without being written.
 */
object ZipExtraction {
    /**
     * Extracts the entries of [input] under [destination], which is created if needed. Throws [ZipRefusedException] when a limit
     * is passed; files already written then are the caller's to delete.
     */
    fun extract(
        input: InputStream,
        destination: File,
        limits: ZipLimits = ZipLimits(),
        accept: (path: String) -> Boolean,
    ): ZipExtractionResult {
        destination.mkdirs()
        val root = destination.canonicalFile
        val files = ArrayList<ExtractedZipFile>()
        val skipped = ArrayList<SkippedZipEntry>()
        var entries = 0
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) {
                    zip.closeEntry()
                    continue
                }
                entries++
                if (entries > limits.maxEntries) throw ZipRefusedException(ZipRefusedException.Reason.TOO_MANY_ENTRIES)

                val path = safePath(entry.name)
                if (path == null) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSAFE_PATH)
                    zip.closeEntry()
                    continue
                }
                if (!accept(path)) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSUPPORTED)
                    zip.closeEntry()
                    continue
                }
                val target = File(root, path)
                if (!target.canonicalPath.startsWith(root.path + File.separator)) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSAFE_PATH)
                    zip.closeEntry()
                    continue
                }
                target.parentFile?.mkdirs()
                val written = copyCapped(zip, target, limits, total, entry)
                total += written
                checkRatio(entry, written, limits)
                files += ExtractedZipFile(path = path, file = target, sizeBytes = written, modifiedMillis = entry.time)
                zip.closeEntry()
            }
        }
        return ZipExtractionResult(files, skipped)
    }

    /**
     * The relative path an entry name stands for, with `\` read as `/`, `.` segments and an empty segment dropped, and macOS's
     * `__MACOSX` resource forks and `._` shadow files left out. Null when the name is not a safe relative path at all.
     */
    fun safePath(rawName: String): String? {
        val name = rawName.replace('\\', '/')
        if (name.isEmpty() || name.startsWith('/') || name.contains('\u0000')) return null
        if (name.length >= 2 && name[1] == ':') return null
        val segments = ArrayList<String>()
        for (segment in name.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> return null
                segment == "__MACOSX" -> return null
                segment.startsWith("._") -> return null
                else -> segments += segment
            }
        }
        return segments.takeIf { it.isNotEmpty() }?.joinToString("/")
    }

    /** Copies the current entry into [target], refusing when the entry or the running total would pass its cap. */
    private fun copyCapped(
        zip: ZipInputStream,
        target: File,
        limits: ZipLimits,
        totalSoFar: Long,
        entry: ZipEntry,
    ): Long {
        var written = 0L
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                written += read
                if (written > limits.maxEntryBytes) throw ZipRefusedException(ZipRefusedException.Reason.ENTRY_TOO_LARGE)
                if (totalSoFar + written > limits.maxTotalBytes) {
                    throw ZipRefusedException(ZipRefusedException.Reason.TOO_LARGE)
                }
                out.write(buffer, 0, read)
            }
        }
        return written
    }

    /** Refuses an entry that expanded far more than its compressed size says it could (a bomb's signature). */
    private fun checkRatio(entry: ZipEntry, written: Long, limits: ZipLimits) {
        val compressed = entry.compressedSize
        if (compressed <= 0L || written < limits.ratioFloorBytes) return
        if (written / compressed > limits.maxRatio) throw ZipRefusedException(ZipRefusedException.Reason.RATIO_TOO_HIGH)
    }

    private const val BUFFER = 64 * 1024
}
