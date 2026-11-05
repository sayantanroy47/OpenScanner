// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Makes a PDF from a comic archive (`.cbz`): a ZIP whose pages are pictures, in the order their names give (FR-CNV-011).
 *
 * The archive is unpacked into a scratch folder, one file per page, and each page goes through [ImagesToPdf] exactly as a picture
 * the person chose would. So every picture format the import reads works here too, and a page that cannot be decoded is left out and
 * named rather than failing the file. Only `.cbz` is supported: a `.cbr` is a RAR archive, which the app cannot open.
 */
class ComicToPdf(
    private val imagesToPdf: ImagesToPdf,
    private val workspace: ConversionWorkspace,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Writes the comic in [archive] to [destination] as a PDF titled [title] and returns what was made. Throws [ConversionException]
     * when the archive cannot be opened, has no pages, or is larger than a conversion will unpack.
     */
    suspend fun convert(
        archive: File,
        title: String,
        options: ImagesToPdfOptions,
        destination: File,
    ): ImagesToPdfResult {
        val scratch = File(workspace.root, "comic-${UUID.randomUUID()}")
        try {
            val sources = withContext(dispatchers.io) { unpackPages(archive, scratch) }
            return imagesToPdf.build(sources, options, title, destination)
        } finally {
            withContext(dispatchers.io) { scratch.deleteRecursively() }
        }
    }

    /** Copies each page of [archive] into [scratch], in page order, and returns them as sources. */
    private fun unpackPages(archive: File, scratch: File): List<ImageSource> {
        val zip = try {
            ZipFile(archive)
        } catch (failure: ZipException) {
            throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
        } catch (failure: java.io.IOException) {
            throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
        }
        zip.use { file ->
            val names = comicPageNames(Collections.list(file.entries()).filterNot { it.isDirectory }.map { it.name })
            if (names.isEmpty()) throw ConversionException(ConversionFailure.NO_READABLE_IMAGES)
            if (names.size > MAX_PAGES) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
            scratch.mkdirs()
            var total = 0L
            return names.mapIndexed { index, name ->
                val entry = file.getEntry(name) ?: throw ConversionException(ConversionFailure.UNREADABLE_FILE)
                val base = name.substringAfterLast('/')
                val target = File(scratch, "${index.toString().padStart(PAGE_DIGITS, '0')}-$base")
                val copied = file.getInputStream(entry).use { input -> copyCapped(input, target, MAX_PAGE_BYTES) }
                total += copied
                if (total > MAX_TOTAL_BYTES) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
                ImageSource(target, base)
            }
        }
    }

    /** Copies at most [limit] bytes; a page that is larger than that is the archive's problem, not a page to decode. */
    private fun copyCapped(input: InputStream, target: File, limit: Long): Long {
        var copied = 0L
        target.outputStream().use { out ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                copied += read
                if (copied > limit) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
                out.write(buffer, 0, read)
            }
        }
        return copied
    }

    companion object {
        /** More pages than this is not a comic a phone should turn into one PDF in one go. */
        const val MAX_PAGES = 2000

        /** No single page is larger than this once it is unpacked. */
        const val MAX_PAGE_BYTES = 64L * 1024 * 1024

        /** Every page together, unpacked. */
        const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024

        private const val PAGE_DIGITS = 5
        private const val BUFFER_BYTES = 64 * 1024
    }
}

/**
 * The entries of a comic archive that are pages, in reading order (FR-CNV-011).
 *
 * A page is a picture file, at any depth in the archive, that is not an operating-system artefact: the `__MACOSX` folder and the
 * hidden `._` files a Mac leaves in a ZIP are skipped, and so is `ComicInfo.xml` and anything else that is not a picture. The order
 * is natural: `page2` comes before `page10`, and `Chapter 1/...` before `Chapter 10/...`.
 */
fun comicPageNames(names: List<String>): List<String> = names
    .filter { isComicPage(it) }
    .sortedWith { a, b -> naturalCompare(a, b) }

/** True when [name] is a picture a comic page can be made from. */
internal fun isComicPage(name: String): Boolean {
    if (name.endsWith('/')) return false
    val segments = name.split('/')
    if (segments.any { it == "__MACOSX" }) return false
    val base = segments.last()
    if (base.isEmpty() || base.startsWith('.')) return false
    val extension = base.substringAfterLast('.', "").lowercase()
    return extension in PICTURE_EXTENSIONS
}

/**
 * The pictures a comic page can be made from: the formats the picture import reads (A5b-024), so a GIF, bitmap or HEIC page is not
 * dropped without a word.
 */
private val PICTURE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

/**
 * Orders two names so that runs of digits compare by their value and everything else by its text. Case is ignored so `Page` and
 * `page` sort together. A tie on the value falls back to the plain text, so the order is total and stable.
 */
internal fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val aDigit = a[i].isDigit()
        val bDigit = b[j].isDigit()
        if (aDigit && bDigit) {
            val aEnd = a.indexOfFirstFrom(i) { !it.isDigit() }
            val bEnd = b.indexOfFirstFrom(j) { !it.isDigit() }
            val aNumber = a.substring(i, aEnd).trimStart('0')
            val bNumber = b.substring(j, bEnd).trimStart('0')
            if (aNumber.length != bNumber.length) return aNumber.length.compareTo(bNumber.length)
            val byValue = aNumber.compareTo(bNumber)
            if (byValue != 0) return byValue
            i = aEnd
            j = bEnd
        } else {
            val byChar = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
            if (byChar != 0) return byChar
            i++
            j++
        }
    }
    val byLength = (a.length - i).compareTo(b.length - j)
    return if (byLength != 0) byLength else a.compareTo(b)
}

/** The index of the first character from [start] that matches [predicate], or the length of the string when none does. */
private fun String.indexOfFirstFrom(start: Int, predicate: (Char) -> Boolean): Int {
    var index = start
    while (index < length && !predicate(this[index])) index++
    return index
}
