// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * What a read of a PDF's content gives back (phase 5.5): the file opened, or why it could not be read. The same shape as
 * [PdfOpenResult] for the reads that come after opening.
 */
sealed interface PdfReadResult<out T> {
    data class Read<T>(val value: T) : PdfReadResult<T>

    /** The file is encrypted and no password was given. */
    data object PasswordRequired : PdfReadResult<Nothing>

    /** The file is encrypted and the password does not open it. */
    data object WrongPassword : PdfReadResult<Nothing>

    /** The file, or the page asked for, cannot be read. */
    data class Unreadable(val reasonKey: String) : PdfReadResult<Nothing>
}

/**
 * An image a page draws through its own resources (FR-PDF-020). [objectNumber] identifies the image in the file, and
 * [resourceName] is the name the page's content draws it by. [displayWidthPt] and [displayHeightPt] are the size the page draws
 * it at, in points; both are zero when the image is drawn by a form rather than by the page itself. [leftPt] and [topPt] are the
 * top-left corner of the box it is drawn in, in page space (points, y down), so a tap on the page can find it (phase 5.5, FR-PDF-012).
 */
data class PdfImageInfo(
    val pageIndex: Int,
    val resourceName: String,
    val objectNumber: Int,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val bitsPerComponent: Int,
    val components: Int,
    val storedBytes: Long,
    val displayWidthPt: Float,
    val displayHeightPt: Float,
    val leftPt: Float = 0f,
    val topPt: Float = 0f,
) {
    /** Whether a point of page space ([xPt], [yPt]) lies inside the box the page draws this image in; false when it is not drawn directly. */
    fun contains(xPt: Float, yPt: Float): Boolean = displayWidthPt > 0f && displayHeightPt > 0f &&
        xPt in leftPt..(leftPt + displayWidthPt) && yPt in topPt..(topPt + displayHeightPt)

    /**
     * The resolution the image is shown at, in pixels per inch, taken from the smaller of the two axes so that a stretched image is
     * not reported as sharp. Null when the page does not draw the image itself.
     */
    val dpi: Float?
        get() = if (displayWidthPt <= 0f || displayHeightPt <= 0f) {
            null
        } else {
            minOf(pixelWidth / (displayWidthPt / POINTS_PER_INCH), pixelHeight / (displayHeightPt / POINTS_PER_INCH))
        }

    companion object {
        const val POINTS_PER_INCH = 72f
    }
}

/**
 * A line of text on a page, with its box in page space: points, origin at the top left of the crop box, y down. [sizePt] is the size
 * of its first character.
 */
data class PdfTextLine(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val sizePt: Float,
)

/** A colour with each channel from 0 to 1. */
data class PdfRgb(val red: Float, val green: Float, val blue: Float) {
    init {
        require(listOf(red, green, blue).all { it in 0f..1f }) { "a colour channel is outside 0..1" }
    }

    companion object {
        val BLACK = PdfRgb(0f, 0f, 0f)
    }
}

/**
 * One edit to a page's content (FR-PDF-012). Coordinates are in page space: points, origin at the top left of the crop box, y down.
 * [fontBytes] is a TrueType or OpenType file whose glyphs draw the text.
 */
sealed interface PdfContentEdit {
    val pageIndex: Int

    /** Text drawn with its baseline starting at ([x], [y]). */
    data class AddText(
        override val pageIndex: Int,
        val text: String,
        val fontBytes: ByteArray,
        val sizePt: Float,
        val color: PdfRgb,
        val x: Float,
        val y: Float,
    ) : PdfContentEdit {
        init {
            require(sizePt > 0f) { "a text size must be positive" }
            require(text.isNotEmpty()) { "there is no text to add" }
        }

        override fun equals(other: Any?): Boolean = other is AddText && pageIndex == other.pageIndex && text == other.text &&
            fontBytes.contentEquals(other.fontBytes) && sizePt == other.sizePt && color == other.color && x == other.x && y == other.y

        override fun hashCode(): Int = pageIndex.hashCode() * 31 + text.hashCode()
    }

    /** An image (JPEG or PNG) drawn in the rectangle ([x], [y], [width], [height]). */
    data class AddImage(
        override val pageIndex: Int,
        val bytes: ByteArray,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
    ) : PdfContentEdit {
        init {
            require(width > 0f && height > 0f) { "an image needs a positive size" }
        }

        override fun equals(other: Any?): Boolean = other is AddImage && pageIndex == other.pageIndex && bytes.contentEquals(other.bytes) &&
            x == other.x && y == other.y && width == other.width && height == other.height

        override fun hashCode(): Int = pageIndex.hashCode() * 31 + bytes.contentHashCode()
    }

    /** Replaces the image the page draws under [resourceName] with the JPEG or PNG [bytes]. */
    data class ReplaceImage(
        override val pageIndex: Int,
        val resourceName: String,
        val bytes: ByteArray,
    ) : PdfContentEdit {
        override fun equals(other: Any?): Boolean = other is ReplaceImage && pageIndex == other.pageIndex &&
            resourceName == other.resourceName && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = resourceName.hashCode() * 31 + bytes.contentHashCode()
    }

    /**
     * Replaces the text of a run: the glyphs inside ([left], [top], [right], [bottom]) are removed from the page, for good, and the
     * new [text] is drawn in [fontBytes] from ([x], [y]). This is the redact-and-overlay edit (FR-PDF-018): the page's original font is
     * not used for the new text, because its glyphs for the new characters are not always in the file.
     */
    data class ReplaceTextRun(
        override val pageIndex: Int,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val text: String,
        val fontBytes: ByteArray,
        val sizePt: Float,
        val color: PdfRgb,
        val x: Float,
        val y: Float,
    ) : PdfContentEdit {
        init {
            require(right > left && bottom > top) { "the run's box is empty" }
            require(text.isNotEmpty()) { "there is no text to write" }
        }

        override fun equals(other: Any?): Boolean = other is ReplaceTextRun && pageIndex == other.pageIndex && text == other.text &&
            left == other.left && top == other.top && right == other.right && bottom == other.bottom &&
            fontBytes.contentEquals(other.fontBytes) && sizePt == other.sizePt && color == other.color && x == other.x && y == other.y

        override fun hashCode(): Int = (pageIndex.hashCode() * 31 + text.hashCode()) * 31 + fontBytes.contentHashCode()
    }

    /** Removes what is under the box from ([left], [top]) to ([right], [bottom]) in page points: text, pictures and lines, for good (A4b-014). */
    data class Redact(
        override val pageIndex: Int,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) : PdfContentEdit {
        init {
            require(right > left && bottom > top) { "the redaction box is empty" }
        }
    }
}

/** The outcome of [PdfEditor.editContent]. */
sealed interface PdfContentResult {
    /**
     * The edits are saved into the file. [wholeFile] is true when the file had to be written in full rather than appended to (a
     * redaction changes what an incremental save may write).
     */
    data class Saved(val sizeBytes: Long, val wholeFile: Boolean) : PdfContentResult

    /** The font has no glyph for [character], so nothing was written. */
    data class MissingGlyph(val character: String) : PdfContentResult

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : PdfContentResult
}

/**
 * The image a per-image target applies to (FR-PDF-020, per-image DPI and quality): the image [resourceName] of output page
 * [pageIndex], scaled to at most [maxDpi] at its displayed size and encoded as JPEG at [jpegQuality]. A zero displayed size leaves
 * the scale alone.
 */
data class PdfImageTarget(
    val pageIndex: Int,
    val resourceName: String,
    val maxDpi: Int,
    val jpegQuality: Int,
    val displayWidthPt: Float,
    val displayHeightPt: Float,
) {
    init {
        require(maxDpi in PdfCompression.MIN_DPI..PdfCompression.MAX_DPI) { "maxDpi $maxDpi is outside the allowed range" }
        require(jpegQuality in PdfCompression.MIN_QUALITY..PdfCompression.MAX_QUALITY) {
            "jpegQuality $jpegQuality is outside the allowed range"
        }
    }
}
