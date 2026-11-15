// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/** The JNI surface of the PDF reader: open a file, count and measure its pages, and read the words on a page. */
internal object NativePdfReader {
    init {
        System.loadLibrary("os_pdf")
    }

    /** A reader for the file; 0 when MuPDF could not start. Check [isOpen]: a file it cannot parse still gets a handle. */
    @JvmStatic external fun open(path: String): Long

    /**
     * A reader for the PDF read through [fd], a descriptor the caller holds (M3 3.2). MuPDF reads a duplicate of it, so the caller
     * may close its own copy at once. Returns 0 when MuPDF could not start; check [isOpen] as for [open].
     */
    @JvmStatic external fun openDescriptor(fd: Int): Long

    /**
     * Tries [password] on an encrypted document. True when the document opens with it, false when it refuses it. A document that
     * needs no password accepts any.
     */
    @JvmStatic external fun authenticate(handle: Long, password: String): Boolean

    /**
     * Writes the open PDF to [path], encrypted with AES-256 under [owner] and [user] passwords. True when the file was written. The
     * device tests use it to make a protected PDF at run time; the app does not write protected files in this phase.
     */
    @JvmStatic external fun saveEncrypted(handle: Long, path: String, owner: String, user: String): Boolean

    @JvmStatic external fun isOpen(handle: Long): Boolean

    @JvmStatic external fun lastError(handle: Long): String

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun pageCount(handle: Long): Int

    /** The page's width and height in points. */
    @JvmStatic external fun pageSize(handle: Long, index: Int): FloatArray

    /**
     * The words on a page, as pairs: the text, then a `float[4]` of `x0, y0, x1, y1` in points from the top-left.
     */
    @JvmStatic external fun words(handle: Long, index: Int): Array<Any?>

    /**
     * Page [index] drawn at [dpi] (the long side capped at [maxEdge] pixels) as a JPEG of [quality]: `[byte[], width, height]`,
     * or an empty array when the page cannot be drawn or the draw was stopped through [cookie] ([newCookie]; 0 for none).
     */
    @JvmStatic external fun renderJpeg(handle: Long, index: Int, dpi: Int, maxEdge: Int, quality: Int, cookie: Long): Array<Any?>

    /**
     * Every file in the document's `EmbeddedFiles` tree, flattened in threes: the name (`String`), the media type (`String`, empty
     * when the stream has none) and the bytes (`ByteArray`). Empty when the document carries no files.
     */
    @JvmStatic external fun embeddedFiles(handle: Long): Array<Any?>

    /**
     * Page [index] drawn at [dpi] as raw 8-bit RGB, three bytes a pixel, with the long side capped at [maxEdge] pixels (0 for no
     * cap): `[byte[], width, height]`, or an empty array when the page cannot be drawn or the draw was stopped through [cookie]
     * ([newCookie]; 0 for none). No lossy step is taken.
     */
    @JvmStatic external fun renderRgb(handle: Long, index: Int, dpi: Int, maxEdge: Int, cookie: Long): Array<Any?>

    /** True when the document cannot be read until a password is given (the viewer says so; it does not ask yet). */
    @JvmStatic external fun needsPassword(handle: Long): Boolean

    /** The label the page shows, such as `iv` or `A-3`, or its number when the document gives it none. */
    @JvmStatic external fun pageLabel(handle: Long, index: Int): String

    /**
     * The outline, flattened in reading order: four objects per entry, `title` (String), `depth` (Int), `page` (Int, -1 when
     * the entry leads outside the document) and `uri` (String, or null when the entry leads to a page).
     */
    @JvmStatic external fun outline(handle: Long): Array<Any?>

    /**
     * The links on a page, three objects each: `box` (`float[4]`, points from the top-left), `uri` (String) and `page`
     * (Int, the page it leads to, or -1 when it leads outside the document).
     */
    @JvmStatic external fun links(handle: Long, index: Int): Array<Any?>

    /** The page recorded as a display list, or 0 when it cannot be read. Free it with [dropDisplayList]. */
    @JvmStatic external fun displayList(handle: Long, index: Int): Long

    @JvmStatic external fun dropDisplayList(handle: Long, list: Long)

    /** About how many bytes display list [list] holds (its paths, text and the images it keeps alive); 0 when it cannot be measured. */
    @JvmStatic external fun displayListBytes(handle: Long, list: Long): Long

    /** A cancellation cookie for [renderTile]; free it with [freeCookie]. */
    @JvmStatic external fun newCookie(): Long

    /** Asks a render using [cookie] to stop. Safe to call from another thread. */
    @JvmStatic external fun abortCookie(cookie: Long)

    @JvmStatic external fun freeCookie(cookie: Long)

    /**
     * A tile of a display list at [scale] pixels per point, its top-left pixel at ([tileX], [tileY]), [width] by [height]
     * pixels, as RGBA rows over white. Null when the render was aborted through [cookie] or failed.
     */
    @JvmStatic external fun renderTile(
        handle: Long,
        list: Long,
        cookie: Long,
        scale: Float,
        tileX: Int,
        tileY: Int,
        width: Int,
        height: Int,
    ): ByteArray?

    /**
     * The characters of a page in reading order: `[IntArray codePoints, FloatArray boxes, FloatArray images]`, four floats a
     * character, in points from the top-left. A line ends with code point 10 and an empty box. `images` holds the box of each
     * picture on the page, four floats each. Empty when the page cannot be read.
     */
    @JvmStatic external fun pageText(handle: Long, index: Int): Array<Any?>

    /** The optional content groups: two objects a layer, its name (String) and whether it is shown (Boolean). */
    @JvmStatic external fun layers(handle: Long): Array<Any?>

    /** Shows or hides layer [index]. The display lists drawn before the change show the old visibility. */
    @JvmStatic external fun setLayerEnabled(handle: Long, index: Int, enabled: Boolean)

    /** The embedded files: three objects a file, its name, its MIME type and its size (Integer, -1 when unknown). */
    @JvmStatic external fun attachments(handle: Long): Array<Any?>

    /** The bytes of embedded file [index], or null when they cannot be read. */
    @JvmStatic external fun attachmentBytes(handle: Long, index: Int): ByteArray?

    /**
     * The files of the EmbeddedFiles tree without their bytes, four objects a file: its name (String), its media type (String, empty when
     * the stream has none), its size (Long, -1 when the file does not say) and its index (Int), which [attachmentBytes] takes. An entry with
     * no file stream is left out. Empty when the document carries no files (R05-014).
     */
    @JvmStatic external fun embeddedFileInfo(handle: Long): Array<Any?>

    /**
     * [displayList] recorded under [cookie], so [abortCookie] stops the recording part-way (R05-013). Returns 0 when the page cannot be read
     * or the recording was stopped; a 0 is never a list and must not be cached. A 0 cookie records without one, as [displayList] does.
     */
    @JvmStatic external fun displayListCancellable(handle: Long, index: Int, cookie: Long): Long

    /** The font dictionaries: three objects a font, its base name, its subtype and whether its program is embedded. */
    @JvmStatic external fun fonts(handle: Long): Array<Any?>

    /** The inspector's facts as key and value pairs: a String key, then a String, Integer or Boolean value. */
    @JvmStatic external fun inspection(handle: Long): Array<Any?>

    /** Adds an embedded file in memory, replacing one of the same name. False when it could not be added. */
    @JvmStatic external fun addAttachment(handle: Long, name: String, mime: String, bytes: ByteArray): Boolean

    /** Removes embedded file [index] in memory. False when it could not be removed. */
    @JvmStatic external fun deleteAttachment(handle: Long, index: Int): Boolean

    /** Appends the in-memory edits to the file at [path], which must be the file this handle was opened from. */
    @JvmStatic external fun saveIncremental(handle: Long, path: String): Boolean

    /** The image count (Integer), then three objects per font: base name, subtype and whether its program is embedded. */
    @JvmStatic external fun pageUsage(handle: Long, index: Int): Array<Any?>
}
