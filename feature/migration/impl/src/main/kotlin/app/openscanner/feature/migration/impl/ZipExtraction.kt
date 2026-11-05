// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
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
    /** Extraction stops when the phone has less free space than this, so an import cannot take the last of it: 512 MiB. */
    val minFreeBytes: Long = 512L * 1024 * 1024,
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

    /** The entry's data is damaged (a CRC or a deflate stream that does not decode). Its partial file is removed; the others are read. */
    DAMAGED,
}

/** A ZIP refused for one of the [ZipLimits]. Nothing from it is imported. */
class ZipRefusedException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { TOO_MANY_ENTRIES, TOO_LARGE, RATIO_TOO_HIGH, ENTRY_TOO_LARGE, NO_SPACE }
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
 * - **Bombs.** The entry count, the running total, each entry's size and the ratio to its compressed size are checked as
 *   the bytes are copied, so a bomb is stopped after its first megabytes, not after it has filled the phone. A ZIP that
 *   lies about its sizes in its headers is still stopped by the byte caps. The ratio uses the compressed size the ZIP
 *   reports, or the compressed bytes read so far for a streamed entry. The free space is checked as well. A refused ZIP
 *   leaves its partial files for the caller to delete.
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
        checkCancelled: () -> Unit = {},
    ): ZipExtractionResult {
        destination.mkdirs()
        val root = destination.canonicalFile
        val files = ArrayList<ExtractedZipFile>()
        val skipped = ArrayList<SkippedZipEntry>()
        val taken = HashSet<String>()
        var entries = 0
        var total = 0L
        val counted = CountingInput(input)
        ZipInputStream(counted).use { zip ->
            while (true) {
                checkCancelled()
                val entry = zip.nextEntry ?: break
                // Directories, and the resource forks a Mac puts in a ZIP, are not files the person made: dropped without a
                // word, so the summary does not count them as left out.
                if (entry.isDirectory || isMacMetadata(entry.name)) {
                    zip.closeEntry()
                    continue
                }
                entries++
                if (entries > limits.maxEntries) throw ZipRefusedException(ZipRefusedException.Reason.TOO_MANY_ENTRIES)

                val wanted = safePath(entry.name)
                if (wanted == null) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSAFE_PATH)
                    zip.closeEntry()
                    continue
                }
                if (!accept(wanted)) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSUPPORTED)
                    zip.closeEntry()
                    continue
                }
                // A ZIP may list one name twice: each copy is kept, under its own name, rather than overwriting the first.
                val path = uniquePath(wanted, taken)
                taken += path
                val target = File(root, path)
                if (!target.canonicalPath.startsWith(root.path + File.separator)) {
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.UNSAFE_PATH)
                    zip.closeEntry()
                    continue
                }
                target.parentFile?.mkdirs()
                val consumedAtStart = counted.count
                val written = try {
                    copyCapped(zip, target, limits, total, entry, checkCancelled) { counted.count - consumedAtStart }
                } catch (damaged: ZipException) {
                    // One damaged entry does not refuse the whole archive (A11b-024): its partial file goes, it is named as left out,
                    // and the entries after it are read on. A ZIP that cannot be read past it still fails in the next read.
                    target.delete()
                    skipped += SkippedZipEntry(entry.name, ZipSkipReason.DAMAGED)
                    runCatching { zip.closeEntry() }
                    continue
                }
                total += written
                files += ExtractedZipFile(path = path, file = target, sizeBytes = written, modifiedMillis = entry.time)
                zip.closeEntry()
            }
        }
        return ZipExtractionResult(files, skipped)
    }

    /**
     * The relative path an entry name stands for, with `\` read as `/`, and `.` and empty segments dropped. Null when the
     * name is not
     * a safe relative path at all.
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
                else -> segments += segment
            }
        }
        return segments.takeIf { it.isNotEmpty() }?.joinToString("/")
    }

    /**
     * [path], or the same name with ` (2)`, ` (3)` ... before its extension when [taken] already holds [path]: the first free one.
     * A name with no extension gets the counter at its end.
     */
    fun uniquePath(path: String, taken: Set<String>): String {
        if (path !in taken) return path
        val slash = path.lastIndexOf('/')
        val folder = path.substring(0, slash + 1)
        val file = path.substring(slash + 1)
        val dot = file.lastIndexOf('.').takeIf { it > 0 } ?: file.length
        var counter = 2
        while (true) {
            val candidate = folder + file.substring(0, dot) + " ($counter)" + file.substring(dot)
            if (candidate !in taken) return candidate
            counter++
        }
    }

    /** True for an entry a Mac writes beside the files it zips: the `__MACOSX` folder, or a `._` shadow file of a name. */
    fun isMacMetadata(rawName: String): Boolean =
        rawName.replace('\\', '/').split('/').any { it == "__MACOSX" || it.startsWith("._") }

    /**
     * Copies the current entry into [target], refusing as soon as the entry, the running total, the ratio or the free
     * space would fail. [compressedSoFar] is the compressed bytes the ZIP has taken for this entry so far: a streamed entry
     * does not record its compressed
     * size until it has been read to the end, so the ratio is judged on what has been read.
     */
    private fun copyCapped(
        zip: ZipInputStream,
        target: File,
        limits: ZipLimits,
        totalSoFar: Long,
        entry: ZipEntry,
        checkCancelled: () -> Unit,
        compressedSoFar: () -> Long,
    ): Long {
        var written = 0L
        var unchecked = 0L
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                checkCancelled()
                val read = zip.read(buffer)
                if (read < 0) break
                written += read
                if (written > limits.maxEntryBytes) throw ZipRefusedException(ZipRefusedException.Reason.ENTRY_TOO_LARGE)
                if (totalSoFar + written > limits.maxTotalBytes) {
                    throw ZipRefusedException(ZipRefusedException.Reason.TOO_LARGE)
                }
                val compressed = if (entry.compressedSize > 0L) entry.compressedSize else compressedSoFar()
                if (ratioExceeded(written, compressed, limits)) {
                    throw ZipRefusedException(ZipRefusedException.Reason.RATIO_TOO_HIGH)
                }
                // Free space is a statfs call: asked on an entry's first piece and then every [SPACE_CHECK_BYTES], not on every
                // 64 KiB piece, which for a large ZIP was over a hundred thousand calls.
                unchecked += read
                if (written == read.toLong() || unchecked >= SPACE_CHECK_BYTES) {
                    unchecked = 0L
                    if ((target.parentFile ?: target).usableSpace < limits.minFreeBytes) {
                        throw ZipRefusedException(ZipRefusedException.Reason.NO_SPACE)
                    }
                }
                out.write(buffer, 0, read)
            }
        }
        return written
    }

    /** True when an entry has expanded far more than its compressed size says it could: a bomb's signature. */
    private fun ratioExceeded(written: Long, compressed: Long, limits: ZipLimits): Boolean =
        compressed > 0L && written >= limits.ratioFloorBytes && written / compressed > limits.maxRatio

    /** Counts the bytes read from the ZIP, which are the compressed bytes of its entries. */
    private class CountingInput(private val delegate: InputStream) : InputStream() {
        var count = 0L
            private set

        override fun read(): Int = delegate.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len).also { if (it > 0) count += it }

        override fun close() = delegate.close()
    }

    private const val BUFFER = 64 * 1024

    /** How many bytes are written between two free-space checks. Far less than any free-space floor worth setting. */
    private const val SPACE_CHECK_BYTES = 8L shl 20
}
