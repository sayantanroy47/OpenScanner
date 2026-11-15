// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * The scan-PDF writer (ARD 10, ADR-0002).
 *
 * The interface exists so the writer can change without touching callers: v1.0 uses MuPDF behind it, built from
 * the vendored source (ADR-0002). Everything above this line -
 * the export pipeline, the share sheet, the size optimizer - talks to `PdfExporter` only.
 *
 * Every implementation must satisfy the same three properties, because they are what the acceptance
 * criteria measure:
 *
 * - pages are added one at a time, so at most one decoded page is in memory (spike S1);
 * - JPEG bytes are embedded unchanged (`DCTDecode`), so there is no generation loss;
 * - the output is deterministic for the same input, which keeps export caching and the golden-file
 *   size tests stable (MuPDF's reproducible option).
 */
interface PdfExporter {
    /**
     * Writes a PDF containing [pages] to [destination], taking each page when the writer is ready for it.
     *
     * A sequence rather than a list so a caller can produce a page (render it, encode it) at the moment it is added and let
     * it go straight after; nothing here asks for the whole document to be held at once.
     *
     * @param textFor the invisible text layer of page `index`, or null when the export carries no searchable text. An
     *   empty list for a page means "this page has no text", which still embeds the text font so the file's structure does
     *   not depend on whether OCR ran.
     */
    suspend fun write(
        destination: String,
        title: String,
        pages: Sequence<PdfPageImage>,
        textFor: ((index: Int) -> List<PdfWord>)? = null,
        /** Files carried inside the PDF, as an evidence document carries its signed record (M1 1.23-03). */
        attachments: List<PdfAttachment> = emptyList(),
    ): PdfWriteResult

    /** The same, for pages already in hand; [textLayers] has one entry per page, or is null for no searchable text. */
    suspend fun write(
        destination: String,
        title: String,
        pages: List<PdfPageImage>,
        textLayers: List<List<PdfWord>>? = null,
    ): PdfWriteResult = write(
        destination,
        title,
        pages.asSequence(),
        textLayers?.let { layers -> { index -> layers.getOrElse(index) { emptyList() } } },
    )

    /** The engine's version, which is part of every render and export cache key (ARD 7.4). */
    val engineVersion: String
}

/** A file attached to a PDF: its name inside the document, its media type and its bytes. */
class PdfAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

/**
 * One page as the writer sees it: its picture, in one of the two forms a scan is stored in, plus the geometry the page
 * should occupy.
 *
 * Two forms, because they are two different files: a JPEG is embedded as it is (no re-encode, so no generation loss), and a
 * black-and-white page is a bitmap that the writer compresses with CCITT Group 4, which is a fifth of the size of the same
 * page as a JPEG and loses nothing.
 */
sealed interface PdfPageImage {
    val widthPx: Int
    val heightPx: Int

    /** Page width in PDF points, already resolved from the paper preset or the pixel size. */
    val widthPt: Float
    val heightPt: Float

    /**
     * A JPEG, embedded unchanged.
     *
     * @property components 1 for a grey JPEG (written as `DeviceGray`), 3 for colour (`DeviceRGB`); the count in the
     *   JPEG's own frame header, which [jpegComponents] reads.
     */
    data class Jpeg(
        val bytes: ByteArray,
        override val widthPx: Int,
        override val heightPx: Int,
        override val widthPt: Float,
        override val heightPt: Float,
        val components: Int = jpegComponents(bytes),
    ) : PdfPageImage {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Jpeg) return false
            return bytes.contentEquals(other.bytes) &&
                widthPx == other.widthPx &&
                heightPx == other.heightPx &&
                widthPt == other.widthPt &&
                heightPt == other.heightPt &&
                components == other.components
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + widthPx
            result = 31 * result + heightPx
            result = 31 * result + widthPt.hashCode()
            result = 31 * result + heightPt.hashCode()
            result = 31 * result + components
            return result
        }
    }

    /**
     * A one-bit page.
     *
     * @property bits rows of `(widthPx + 7) / 8` bytes, most significant bit first, **1 = white and 0 = black** (the PDF
     *   `DeviceGray` convention, so a page that is all `0xFF` is blank paper).
     */
    data class Bilevel(
        val bits: ByteArray,
        override val widthPx: Int,
        override val heightPx: Int,
        override val widthPt: Float,
        override val heightPt: Float,
    ) : PdfPageImage {
        init {
            require(bits.size >= ((widthPx + 7) / 8) * heightPx) {
                "a ${widthPx}x$heightPx bilevel page needs ${((widthPx + 7) / 8) * heightPx} bytes, got ${bits.size}"
            }
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Bilevel) return false
            return bits.contentEquals(other.bits) &&
                widthPx == other.widthPx &&
                heightPx == other.heightPx &&
                widthPt == other.widthPt &&
                heightPt == other.heightPt
        }

        override fun hashCode(): Int {
            var result = bits.contentHashCode()
            result = 31 * result + widthPx
            result = 31 * result + heightPx
            result = 31 * result + widthPt.hashCode()
            result = 31 * result + heightPt.hashCode()
            return result
        }
    }

    companion object {
        /**
         * The number of colour components in a JPEG's frame header (`SOF0`..`SOF15`), or 3 when the header cannot be found.
         *
         * Read from the bytes rather than assumed, because a grey scan written as `DeviceRGB` would be rejected by a strict
         * reader and one written as `DeviceGray` from a colour JPEG would lose its colour.
         */
        fun jpegComponents(bytes: ByteArray): Int {
            var i = 2
            while (i + 9 < bytes.size) {
                if (bytes[i] != 0xFF.toByte()) return DEFAULT_COMPONENTS
                val marker = bytes[i + 1].toInt() and 0xFF
                if (marker == 0xFF) {
                    i++
                    continue
                }
                val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isFrame) return (bytes[i + 9].toInt() and 0xFF).takeIf { it == 1 || it == 3 } ?: DEFAULT_COMPONENTS
                val length = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                i += 2 + length
            }
            return DEFAULT_COMPONENTS
        }

        private const val DEFAULT_COMPONENTS = 3
    }
}

/**
 * One recognised word for the invisible text layer (FR-OCR-004).
 *
 * The boxes are in page-relative units, `[0, 1]` from the top-left, so an exporter can place the
 * text without knowing the page's pixel or point size. The box is the word's upright extent on the page whatever way its text
 * runs; [rotation] says which way that is.
 */
data class PdfWord(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** 0-1; below a threshold an exporter may drop the word rather than write nonsense. */
    val confidence: Float = 1f,
    /**
     * The way the word's text runs, as a quarter turn clockwise on the page as shown: 0 left to right, 90 top to bottom, 180
     * upside down (right to left), 270 bottom to top. The run is drawn along it, so selecting or searching a turned word
     * highlights the word and not a sideways strip across it.
     */
    val rotation: Int = 0,
)

sealed interface PdfWriteResult {
    data class Written(val path: String, val sizeBytes: Long) : PdfWriteResult

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : PdfWriteResult
}
