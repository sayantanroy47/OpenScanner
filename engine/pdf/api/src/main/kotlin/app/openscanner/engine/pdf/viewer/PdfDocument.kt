// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import java.io.File

/**
 * Opens PDF files for reading (M3 3.1, FR-VWR-001 to FR-VWR-004).
 *
 * The engine is one per process. Each [open] gives its own [PdfDocument], which owns its own engine state and is used from
 * one place at a time through its own methods; nothing here is shared between two open documents.
 */
interface PdfEngine {
    /**
     * Opens [source]. [password] is tried when the document is encrypted; a document that needs one and is opened without it
     * throws [PdfOpenException] with [PdfOpenFailure.PASSWORD_REQUIRED], and one given a password it does not accept throws
     * [PdfOpenFailure.WRONG_PASSWORD]. Throws [PdfOpenException] too when the source is not a PDF this engine can read.
     */
    suspend fun open(source: PdfSource, password: String? = null): PdfDocument
}

/**
 * Where a PDF is read from. The engine never copies it: a file is opened by its path, and a descriptor is read through its own
 * stream, so a document the app does not own (a content URI another app grants) is read in place.
 */
sealed interface PdfSource {
    /** A file the app can open by its path. */
    data class FilePath(val path: File) : PdfSource

    /**
     * A readable, seekable descriptor the caller holds. The engine duplicates it for as long as the document is open, so the
     * caller may close its own copy as soon as [PdfEngine.open] returns.
     */
    data class Descriptor(val fd: Int) : PdfSource
}

/** Why a document could not be opened. */
class PdfOpenException(val reason: PdfOpenFailure, message: String = reason.name) : Exception(message)

enum class PdfOpenFailure {
    /** The document is encrypted and no password was given, or the one given was not tried. The viewer asks for one. */
    PASSWORD_REQUIRED,

    /** A password was given and the document does not accept it. */
    WRONG_PASSWORD,

    /** The file is not a readable PDF, or is damaged beyond what the parser can recover. */
    UNREADABLE,

    /** The file reads as a PDF and has no pages. */
    NO_PAGES,

    /**
     * The parser stopped while reading the file, or stopped answering, so the file could not be opened safely (FR-SEC-013). The
     * app is unaffected: the parser ran in its own process, which has been stopped and will start again for the next file.
     */
    UNSAFE,
}

/**
 * An open document. Geometry is in points (1/72 inch) from the top-left corner of each page, and page indices are zero-based.
 *
 * Every method may suspend while the engine works, and a cancelled caller stops the work it asked for: a tile in progress is
 * abandoned, and a page not yet read is never read.
 */
interface PdfDocument {
    val pageCount: Int

    suspend fun pageSize(index: Int): PdfSize

    /** The label printed on the page (`iv`, `A-3`), or the page's number when the document has no label for it. */
    suspend fun pageLabel(index: Int): String

    /** The outline (bookmarks) in reading order, each entry with its depth. Empty when the document has none. */
    suspend fun outline(): List<PdfOutlineItem>

    /** The links on a page. */
    suspend fun links(index: Int): List<PdfLink>

    /**
     * A tile of a page, rendered at the request's scale. Null when the render failed or when the page cannot be drawn; a
     * cancelled caller gets [kotlinx.coroutines.CancellationException] instead.
     */
    suspend fun renderTile(request: TileRequest): RenderedTile?

    /** The characters of a page in reading order, with their boxes. */
    suspend fun pageText(index: Int): PdfPageText

    /** Releases the document. Any render still running stops; the document may not be used afterwards. */
    suspend fun close()
}

/** A page's size in points. */
data class PdfSize(val width: Float, val height: Float)

/** A rectangle in points from the top-left corner of a page: [left] to [right] and [top] to [bottom]. */
data class PdfRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isEmpty: Boolean get() = right <= left || bottom <= top
}

/** Where a link or an outline entry leads. */
sealed interface PdfLinkTarget {
    /** A page of this document, by index. */
    data class Page(val index: Int) : PdfLinkTarget

    /**
     * An address outside the document. The app never fetches it: the person is asked, and the system opens it in whatever
     * app they choose.
     */
    data class External(val uri: String) : PdfLinkTarget
}

/** A link on a page: a box to tap and where it leads. */
data class PdfLink(val bounds: PdfRect, val target: PdfLinkTarget)

/** One entry of the outline. [target] is null when the entry leads nowhere the document can say. */
data class PdfOutlineItem(val title: String, val depth: Int, val target: PdfLinkTarget?)

/**
 * A request for one tile of a page: the page at [scale] pixels per point, with the tile's top-left pixel at ([left], [top])
 * on the scaled page, [width] by [height] pixels.
 */
data class TileRequest(
    val page: Int,
    val scale: Float,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/** A rendered tile: [width] by [height] pixels, four bytes a pixel (RGBA), rows from the top, over white paper. */
class RenderedTile(val width: Int, val height: Int, val rgba: ByteArray) {
    init {
        require(width >= 0 && height >= 0) { "A tile has no negative size" }
        // In Long: a large enough width times height overflows Int and could wrap to the size of a much smaller array.
        val needed = width.toLong() * height * 4
        require(rgba.size.toLong() == needed) { "A ${width}x$height tile needs $needed bytes" }
    }
}

/**
 * The characters of one page, in reading order. [codePoints] and the boxes line up: the box of character `i` is the four
 * floats at `4 * i` (left, top, right, bottom, in points from the top-left). A line ends with code point [NEWLINE], whose box
 * is empty.
 *
 * [images] are the boxes of the pictures on the page (in the same points), which the reading themes leave natural. Empty when
 * the page has none, or when the engine did not look for them.
 */
class PdfPageText(
    val codePoints: IntArray,
    val boxes: FloatArray,
    val images: List<PdfRect> = emptyList(),
    /**
     * Per character, true when its font is bold (M3 5.2, headings). Empty when the engine did not say, in which case no character
     * is bold.
     */
    val bold: BooleanArray = BooleanArray(0),
) {
    init {
        require(boxes.size == codePoints.size * 4) { "Each character needs four box values" }
        require(bold.isEmpty() || bold.size == codePoints.size) { "Each character needs a bold flag, or none" }
    }

    /** True when character [index] is set in a bold font. */
    fun isBold(index: Int): Boolean = bold.isNotEmpty() && bold[index]

    val size: Int get() = codePoints.size

    fun box(index: Int): PdfRect = PdfRect(
        left = boxes[4 * index],
        top = boxes[4 * index + 1],
        right = boxes[4 * index + 2],
        bottom = boxes[4 * index + 3],
    )

    companion object {
        const val NEWLINE: Int = 10

        val EMPTY: PdfPageText = PdfPageText(IntArray(0), FloatArray(0))
    }
}
