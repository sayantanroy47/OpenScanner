// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the PDF editor (`mupdf_edit_jni.c`).
 *
 * A session is one MuPDF context. It holds the source documents a call opens and the one output it builds, because a page
 * can only be copied between documents of the same context. A session is used from one thread at a time and ended with
 * [end], which frees everything in it.
 *
 * Functions that can fail return a negative status (or null for the arrays), and the message is in [lastError]. The
 * document indexes are the ones [open] and [createOutput] return.
 */
internal object NativePdfEdit {
    init {
        System.loadLibrary("os_pdf")
    }

    /** A failure the message in [lastError] describes. */
    const val FAILED = -1

    /** [open]: the file is encrypted and no password was given. */
    const val PASSWORD_REQUIRED = -2

    /** [open]: the file is encrypted and the password does not open it. */
    const val WRONG_PASSWORD = -3

    /** [editInPlace]: the page tree is not a single flat list, so the file must be written again instead. */
    const val NOT_FLAT = -4

    /** [addText]: the embedded font has no glyph for a character of the text; [lastError] names it. */
    const val MISSING_GLYPH = -5

    /** A new session, or 0 when MuPDF could not start. */
    @JvmStatic external fun begin(): Long

    @JvmStatic external fun end(session: Long)

    @JvmStatic external fun lastError(session: Long): String

    /** Opens a file of the session; returns its document index, or one of the negative statuses above. */
    @JvmStatic external fun open(session: Long, path: String, password: String): Int

    /** The number of pages of document [document], or [FAILED]. */
    @JvmStatic external fun pageCount(session: Long, document: Int): Int

    /** The crop-box width and height in points, and the effective rotation of page [index]: `[width, height, rotation]`. Empty when unreadable. */
    @JvmStatic external fun pageBox(session: Long, document: Int, index: Int): FloatArray

    /** The permission bits of document [document] (see `PdfPermissions`). */
    @JvmStatic external fun permissions(session: Long, document: Int): Int

    /** Whether document [document] has an encryption dictionary. */
    @JvmStatic external fun encrypted(session: Long, document: Int): Boolean

    /** The bookmark titles of document [document], in outline order; null when the outline cannot be read. */
    @JvmStatic external fun bookmarkTitles(session: Long, document: Int): Array<String>?

    /** The bookmark layout, as pairs of page index and depth, in the same order as [bookmarkTitles]; null when unreadable. */
    @JvmStatic external fun bookmarkLayout(session: Long, document: Int): IntArray?

    /** Creates the output document of the session; returns its index. */
    @JvmStatic external fun createOutput(session: Long): Int

    /** Appends page [page] of document [document] to [output], turned to [rotation] degrees. */
    @JvmStatic external fun appendPage(session: Long, output: Int, document: Int, page: Int, rotation: Int): Int

    /**
     * Carries the annotations, link destinations and form widgets of every source page into its copy in [output] (phase 3.5).
     * Call once every page is added and before the output is written.
     */
    @JvmStatic external fun carryAnnotations(session: Long, output: Int): Int

    /** Appends a blank page of [widthPt] by [heightPt] points to [output] (phase 3.5, insert blank page). */
    @JvmStatic external fun appendBlank(session: Long, output: Int, widthPt: Float, heightPt: Float): Int

    /** Writes the outline of [output]: [titles] and [layout] (pairs of page index and depth, one pair per title). */
    @JvmStatic external fun setBookmarks(session: Long, output: Int, titles: Array<String>, layout: IntArray): Int

    /**
     * Converts every page of the document at [source] (opened by the handler [format] names, `.xps` or `.oxps`) into a PDF written
     * to [destination] and titled [title] (phase 5.4b, FR-CNV-011). Returns the number of pages written, or [FAILED] with the reason
     * in [lastError]. The outline, when it can be read, becomes the PDF's bookmarks.
     */
    @JvmStatic external fun convertToPdf(
        session: Long,
        source: String,
        format: String,
        destination: String,
        title: String,
    ): Int

    /**
     * Recompresses the images of [output]: downsampled above [maxDpi] and re-encoded as JPEG at [quality]. [colorMode] is
     * `PdfColorMode.code` (0 keep, 1 grey, 2 black and white), applied first as a pixel pass.
     */
    @JvmStatic external fun rewriteImages(session: Long, output: Int, maxDpi: Int, quality: Int, colorMode: Int): Int

    /**
     * Copies the document information (author, subject, keywords, creator and the creation date) of document [document] onto
     * [output], so a rewrite keeps it, and sets its modification date to [modDate], a PDF date string ("D:20261029143000Z"), because
     * the output is made now (A4d-021); an empty [modDate] keeps the source's. [save] then sets the title and the producer. Call
     * before [save].
     */
    @JvmStatic external fun copyInfo(session: Long, output: Int, document: Int, modDate: String): Int

    /**
     * Writes [output] to [destination] in full. [encryption] is `PdfEncryption.NONE` or `PdfEncryption.AES_256`, [permissions]
     * the permission bits, and [id] the sixteen bytes of the file's `/ID`.
     */
    @JvmStatic external fun save(
        session: Long,
        output: Int,
        destination: String,
        title: String,
        id: ByteArray,
        encryption: Int,
        permissions: Int,
        userPassword: String,
        ownerPassword: String,
        objectStreams: Boolean,
    ): Int

    /** Fonts of [output] are subset to the glyphs it draws (FR-PDF-020). */
    @JvmStatic external fun subsetFonts(session: Long, output: Int): Int

    /** Removes the thumbnail images of every page of [output] (FR-PDF-020). */
    @JvmStatic external fun dropThumbnails(session: Long, output: Int): Int

    /** The image XObject names the page's own resources hold, in the order [pageImageInfo] describes them; null when unreadable. */
    @JvmStatic external fun pageImageNames(session: Long, document: Int, page: Int): Array<String>?

    /**
     * Ten floats per image named by [pageImageNames]: object number, pixel width, pixel height, bits per component, components,
     * stored bytes, displayed width and height in points (0 when the page does not draw it directly), then the left and top of the
     * box it is drawn in, in page space. Null when unreadable.
     */
    @JvmStatic external fun pageImageInfo(session: Long, document: Int, page: Int): FloatArray?

    /**
     * Recompresses the image XObject [name] of [page] of [output]: scaled to at most [maxDpi] at its displayed size and encoded as
     * JPEG at [quality]. Returns 1 when rewritten, 0 when left as it was, and a negative status on failure.
     */
    @JvmStatic external fun rewriteImageOn(
        session: Long,
        output: Int,
        page: Int,
        name: String,
        maxDpi: Int,
        quality: Int,
        displayWidth: Float,
        displayHeight: Float,
    ): Int

    /**
     * Adds a line of text in the embedded TrueType font [font] to [page] of [document]. The baseline starts at (x, y), in page
     * space (points, y down). Returns [MISSING_GLYPH] when the font has no glyph for a character, with the character in [lastError].
     */
    @JvmStatic external fun addText(
        session: Long,
        document: Int,
        page: Int,
        font: ByteArray,
        text: ByteArray,
        size: Float,
        red: Float,
        green: Float,
        blue: Float,
        x: Float,
        y: Float,
    ): Int

    /** Adds the JPEG or PNG [bytes] to [page], drawn in the rectangle (x, y, width, height) of page space. */
    @JvmStatic external fun addImage(
        session: Long,
        document: Int,
        page: Int,
        bytes: ByteArray,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): Int

    /** Replaces the image XObject [name] that [page] draws with the JPEG or PNG [bytes]. */
    @JvmStatic external fun replaceImage(session: Long, document: Int, page: Int, name: String, bytes: ByteArray): Int

    /**
     * A redaction, for good (FR-PDF-018). [rects] holds rectangles of page space, four floats each (left, top, right, bottom): the
     * first is the box the person drew, the others the boxes of the words it touches ([RedactionWords.regions]). Text goes under the
     * first; under all of them the pixels of pictures are cleared, line art that touches them goes, and a black box is left. A picture
     * that was a JPEG is stored as a JPEG again. The touched words' own text is removed with [removeTextAt].
     */
    @JvmStatic external fun redactRegions(session: Long, document: Int, page: Int, rects: FloatArray): Int

    /**
     * Removes the glyphs drawn over [points] (x, y pairs in page space) from [page], and nothing else: no picture, line art or black
     * box. A redaction passes the middle of every character of each word its box touches ([RedactionWords]), so the whole word goes.
     */
    @JvmStatic external fun removeTextAt(session: Long, document: Int, page: Int, points: FloatArray): Int

    /**
     * Every character of [page] as [RedactionWords.FIELDS] floats: its code, then the left, top, right and bottom of its box in page
     * space; a row whose code is [RedactionWords.LINE_END] ends a line. Null when the page cannot be read.
     */
    @JvmStatic external fun pageCharBoxes(session: Long, document: Int, page: Int): FloatArray?

    /**
     * Removes the old glyphs of a text run inside the rectangle (x0, y0) to (x1, y1) of page space, before its new text is overlaid
     * (A4b-015). Line art goes only when it lies wholly inside, so a table rule crossing the run stays, and images are left whole.
     */
    @JvmStatic external fun clearTextRun(session: Long, document: Int, page: Int, x0: Float, y0: Float, x1: Float, y1: Float): Int

    /** The text lines of [page], joined by newlines; null when unreadable. */
    @JvmStatic external fun pageTextLineTexts(session: Long, document: Int, page: Int): String?

    /** Five floats per line of [pageTextLineTexts]: left, top, right, bottom in page space and the first character's size. */
    @JvmStatic external fun pageTextLineBoxes(session: Long, document: Int, page: Int): FloatArray?

    /** Whether [document] can be saved incrementally (not when it is redacted or repaired). */
    @JvmStatic external fun canSaveIncrementally(session: Long, document: Int): Boolean

    /** Writes [document] to [destination] in full, keeping its encryption. */
    @JvmStatic external fun writeDocument(session: Long, document: Int, destination: String, objectStreams: Boolean): Int

    /**
     * Keeps pages [keep] (page indexes of document [document], in output order) turned to the matching absolute
     * [rotations], and removes the rest from the page tree. Returns [NOT_FLAT] when the tree cannot be edited this way.
     */
    @JvmStatic external fun editInPlace(session: Long, document: Int, keep: IntArray, rotations: IntArray): Int

    /** Appends the changes made by [editInPlace] to the file document [document] was opened from. */
    @JvmStatic external fun saveIncremental(session: Long, document: Int): Int

    /**
     * Makes a form XObject of page [page] of source [document], in the output: its content and resources are copied once, and its
     * matrix turns it to the displayed frame (phase 5.1). Returns the handle [drawPage] uses, or [FAILED].
     */
    @JvmStatic external fun registerPage(session: Long, output: Int, document: Int, page: Int): Int

    /** Makes an image XObject of a JPEG of [components] (1 or 3) colour channels, embedded unchanged. Returns its handle, or [FAILED]. */
    @JvmStatic external fun registerJpeg(
        session: Long,
        output: Int,
        jpeg: ByteArray,
        widthPx: Int,
        heightPx: Int,
        components: Int,
    ): Int

    /**
     * Replaces the content and resources of output page [page] (a blank page from [appendBlank]) with [content]. [pieceIds] names the
     * XObjects the content draws (`OsX<id>`), [handles] are their handles, and [alphas] the opacities (`OsGS<k>`).
     */
    @JvmStatic external fun drawPage(
        session: Long,
        output: Int,
        page: Int,
        content: ByteArray,
        pieceIds: IntArray,
        handles: IntArray,
        alphas: FloatArray,
    ): Int

    /**
     * Sets the visible area of output page [index] to the rectangle (x0, y0)-(x1, y1), in the displayed frame of the page (after its
     * rotation). The crop box is written in the page's stored space.
     */
    @JvmStatic external fun setDisplayCrop(session: Long, output: Int, index: Int, x0: Float, y0: Float, x1: Float, y1: Float): Int

    /** Lists the image XObjects of page [page] of [document], including those in forms; returns how many, or [FAILED]. */
    @JvmStatic external fun listImages(session: Long, document: Int, page: Int): Int

    /** The raw bytes of image [index] of the last list, exactly as the file stores them; null when unreadable. */
    @JvmStatic external fun imageBytes(session: Long, index: Int): ByteArray?

    /** The filter names of image [index], joined with commas; empty when it has none. */
    @JvmStatic external fun imageFilter(session: Long, index: Int): String

    /** `[width, height, bitsPerComponent]` of image [index]; zeros where the image lacks an entry. */
    @JvmStatic external fun imageGeometry(session: Long, index: Int): IntArray

    /**
     * Image [index] of the last list decoded and written as a PNG file (grey or RGB), for a stream that is not a whole image file; null
     * when it cannot be decoded, is a stencil mask, or is over 40 million pixels.
     */
    @JvmStatic external fun imagePng(session: Long, index: Int): ByteArray?

    /** The page resource name image [index] of the last list has (phase 5.1, FR-PDF-017); empty for an image inside a form. */
    @JvmStatic external fun imageName(session: Long, index: Int): String

    /**
     * Places the annotations of source page [srcPage] of [document] on output page [outputPage], through the matrix
     * (a, b, c, d, e, f) the page was drawn with (phase 5.1, FR-PDF-015).
     */
    @JvmStatic external fun carryPlacedAnnotations(
        session: Long,
        output: Int,
        outputPage: Int,
        document: Int,
        srcPage: Int,
        a: Float,
        b: Float,
        c: Float,
        d: Float,
        e: Float,
        f: Float,
    ): Int

    /**
     * Removes the images named [names] from the content and the resources of page [index] of [document] (phase 5.1, FR-PDF-017). The
     * change is in memory until [saveDocument] writes the file.
     */
    @JvmStatic external fun removeImages(session: Long, document: Int, index: Int, names: Array<String>): Int

    /** Writes [document] to [destination] in full: a rewrite with garbage collected, for a document opened without a password. */
    @JvmStatic external fun saveDocument(session: Long, document: Int, destination: String): Int
}
