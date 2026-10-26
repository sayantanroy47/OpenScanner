// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

/**
 * What kind of file something is, decided from its first bytes (M1 1.12-03).
 *
 * Never from the name or the MIME type the sender claimed: a file shared from a messenger is often called `.jpg` and is a
 * WebP, and a content URI may carry no extension at all. The bytes are the authority.
 */
enum class ImportFormat(val isPicture: Boolean) {
    JPEG(true),
    PNG(true),
    WEBP(true),
    BMP(true),
    GIF(true),
    HEIC(true),
    AVIF(true),

    /** One or more pages; read with the document engine, one scan page per image in the file. */
    TIFF(false),

    /** Read with the document engine, one scan page per PDF page. */
    PDF(false),
    UNKNOWN(false),
    ;

    /** True for the formats the document engine reads: they can hold more than one page. */
    val isDocument: Boolean get() = this == TIFF || this == PDF
}

/** Recognises a file by its first bytes. */
object ImportSniffer {
    /** The number of bytes [detect] needs to see: a PDF's header may sit anywhere in the first kilobyte. */
    const val HEAD_BYTES = 1024

    fun detect(head: ByteArray): ImportFormat {
        fun starts(vararg bytes: Int, at: Int = 0): Boolean =
            head.size >= at + bytes.size && bytes.indices.all { head[at + it].toInt() and 0xFF == bytes[it] }

        fun ascii(text: String, at: Int): Boolean =
            head.size >= at + text.length && text.indices.all { head[at + it].toInt().toChar() == text[it] }

        return when {
            starts(0xFF, 0xD8, 0xFF) -> ImportFormat.JPEG

            starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> ImportFormat.PNG

            ascii("RIFF", 0) && ascii("WEBP", 8) -> ImportFormat.WEBP

            ascii("BM", 0) && head.size > 14 -> ImportFormat.BMP

            ascii("GIF87a", 0) || ascii("GIF89a", 0) -> ImportFormat.GIF

            ascii("ftyp", 4) -> brand(head)

            starts(0x49, 0x49, 0x2A, 0x00) || starts(0x4D, 0x4D, 0x00, 0x2A) -> ImportFormat.TIFF

            // The header may be preceded by a few bytes of junk; the specification allows the first 1024, and readers accept it
            // there, so a PDF that a mail program prefixed with a line of its own is still a PDF.
            (0..minOf(head.size, HEAD_BYTES) - PDF_MAGIC.length).any { ascii(PDF_MAGIC, it) } -> ImportFormat.PDF

            else -> ImportFormat.UNKNOWN
        }
    }

    private const val PDF_MAGIC = "%PDF-"

    /** The ISO base media file brands: `avif` and `avis` are AVIF, the `he*` and `mif1` family are HEIC. */
    private fun brand(head: ByteArray): ImportFormat {
        val major = String(head, 8, minOf(4, head.size - 8), Charsets.US_ASCII)
        return when (major) {
            "avif", "avis" -> ImportFormat.AVIF
            "heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1" -> ImportFormat.HEIC
            else -> ImportFormat.UNKNOWN
        }
    }
}
