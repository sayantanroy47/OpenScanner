// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * Writes pages the workbench draws (phase 5.1, FR-PDF-006, 013, 014, 015, 016, 017): headers and footers, stamps, watermarks, N-up sheets,
 * booklet sheets and overlays. A page is not copied from a source as it is; each output page is a new page whose content stream
 * the caller wrote, and which draws pieces (pages of a source, or JPEG images) that are written once and shared.
 *
 * Every write goes to a temporary file that is flushed and renamed over the destination, as [PdfEditor.assemble] does (FR-PDF-008).
 */
interface PdfComposer {
    /** Writes [PdfComposition.pages] to [PdfComposition.destination]. */
    suspend fun compose(composition: PdfComposition): PdfWriteResult

    /**
     * Reads the images of the given [pages] of the file at [path] and hands each one to [sink] as it is read, untouched: a JPEG image
     * is its file bytes exactly (FR-PDF-017). The sink runs on the caller's thread of the call.
     */
    suspend fun extractImages(path: String, password: String?, pages: List<Int>, sink: (ExtractedImage) -> Unit): PdfImageExtraction

    /**
     * Writes the file at [path] to [destination] with the page-level images of [pages] removed from their content and resources (phase 5.1,
     * FR-PDF-017). Every other object is written as it was. An encrypted file is refused, because a full rewrite would drop its protection.
     */
    suspend fun removeImages(path: String, password: String?, pages: List<Int>, destination: String, title: String): PdfWriteResult
}

/** One file a composition draws pages or images from. [password] is needed only when the file is encrypted. */
data class PdfCompositionSource(val path: String, val password: String?)

/**
 * A reusable piece a page can draw. The composition holds each piece once; the pages name the ones they draw.
 */
sealed interface PdfPiece {
    /**
     * Page [page] of the source at [source] (an index into [PdfComposition.sources]). It is drawn in its displayed frame, which is the
     * page as a viewer shows it, so a caller places it in the box of a [PdfPageInfo] of the same source.
     */
    data class SourcePage(val source: Int, val page: Int) : PdfPiece

    /**
     * A JPEG of [widthPx] by [heightPx] pixels with [components] colour channels (1 for grey, 3 for colour). The bytes are embedded as
     * they are (DCTDecode), so the image keeps its quality.
     */
    class Jpeg(val bytes: ByteArray, val widthPx: Int, val heightPx: Int, val components: Int) : PdfPiece {
        init {
            require(components == 1 || components == 3) { "a JPEG has one or three components" }
            require(widthPx > 0 && heightPx > 0) { "a JPEG has a size" }
        }
    }
}

/**
 * One page of a composition.
 *
 * [content] is the page's content stream. It may draw [PdfPiece]s named with the index they have in [PdfComposition.pieces] (see
 * `ContentStream.xobject`), the Helvetica font named `OsF1`, and opacities named by their index in [alphas] (`OsGS<k>`).
 * [pieces] lists the piece indices the content draws, so only those are written onto the page.
 */
class ComposedPage(
    val widthPt: Float,
    val heightPt: Float,
    val content: ByteArray,
    val pieces: List<Int>,
    val alphas: List<Float> = emptyList(),
    /**
     * The source pages the page places, each with the matrix it is drawn by. The writer carries each one's annotations through the same
     * matrix, so an annotation follows its page into an N-up sheet, a booklet face or an overlay (phase 5.1, FR-PDF-015).
     */
    val placements: List<PdfPlacement> = emptyList(),
) {
    init {
        require(widthPt > 0f && heightPt > 0f) { "a page has a size" }
        require(alphas.all { it in 0f..1f }) { "an opacity is between 0 and 1" }
    }
}

/**
 * A source page drawn on a composed page: the index of its piece in [PdfComposition.pieces], and the affine matrix (`a b c d e f`) that
 * takes the page's displayed frame onto the composed page.
 */
data class PdfPlacement(val piece: Int, val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float)

/**
 * A whole composition: where it goes, the files it draws from, its pieces and its pages in order.
 *
 * @property title the document's title, as [PdfAssembly.title] has it.
 * @property bookmarks the outline of the output, as [PdfAssembly.bookmarks] has it: each [PdfBookmark.pageIndex] is a page of the
 *   composition's output, not of a source. Empty when the output has no outline. Declared last so that existing callers still compile.
 */
data class PdfComposition(
    val destination: String,
    val title: String,
    val sources: List<PdfCompositionSource>,
    val pieces: List<PdfPiece>,
    val pages: List<ComposedPage>,
    /** Called after each page is composed, with how many are done of how many, for real progress (Milestone R, R.14). */
    val onPage: ((done: Int, total: Int) -> Unit)? = null,
    val bookmarks: List<PdfBookmark> = emptyList(),
)

/** One image read by [PdfComposer.extractImages]: where it was, what it is, and its bytes. */
class ExtractedImage(
    /** The zero-based page the image is on, as the caller numbered it. */
    val page: Int,
    /** The image's place in the page's list, in the order it is found. */
    val index: Int,
    /** The filter names the stream uses, such as `DCTDecode`; empty when the stream is stored plain. */
    val filter: String,
    val widthPx: Int,
    val heightPx: Int,
    val bitsPerComponent: Int,
    /**
     * The image's file bytes. A `DCTDecode` image is its stream as the file stores it (a JPEG file), and so is a `JPXDecode` one (a JPEG
     * 2000 file). Any other stream is decoded and written as a PNG file, and [png] is true.
     */
    val bytes: ByteArray,
    /** Whether [bytes] is a PNG the engine made from the decoded image, rather than the stream as stored. */
    val png: Boolean = false,
)

/** The outcome of [PdfComposer.extractImages]. */
sealed interface PdfImageExtraction {
    /**
     * Every requested page was read; [count] images were handed to the sink. [skipped] images could not be handed on: a stencil mask,
     * a picture too large to decode, or one whose data cannot be decoded.
     */
    data class Extracted(val count: Int, val skipped: Int = 0) : PdfImageExtraction

    /** The file needs a password that was not given, or the given one does not open it. */
    data object PasswordRequired : PdfImageExtraction

    /** The file cannot be read, or a page could not be listed; [reasonKey] names why. */
    data class Failed(val reasonKey: String, val cause: Throwable? = null) : PdfImageExtraction
}
