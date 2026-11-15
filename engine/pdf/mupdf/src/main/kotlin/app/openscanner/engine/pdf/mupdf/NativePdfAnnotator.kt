// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the annotation layer (M3 3.3): read, add, change and remove the annotations of a page, and save the
 * document incrementally. The handle is the reader's handle ([NativePdfReader]), so one open document serves both.
 *
 * Geometry is in points from the top-left corner of the page, as the reader's is. Annotations are addressed by the number of
 * their PDF object. The functions are called from the document's actor only. The layout of the values is in
 * `mupdf_annot_jni.c`; [PdfAnnotationCodec] is the Kotlin side of it.
 */
internal object NativePdfAnnotator {
    init {
        System.loadLibrary("os_pdf")
    }

    /**
     * Every annotation on page [index], `ANNOT_STRIDE` objects each: id (Int), type (Int), rect (float[4]), colour (float[n]),
     * opacity (Float), contents (UTF-8 byte[]), quads (float[8k]), points (float[2m]), strokes (int[]), border (Float),
     * interior colour (float[n]), line ending (Int), font size (Float), line start (Int), cloudy (Int), callout (float[2k]),
     * author (UTF-8), in-reply-to (Int), review state (Int), link URI (UTF-8), link page (Int), stamp name (UTF-8), attachment name,
     * type and bytes, dashed border (Int). An annotation MuPDF cannot read has a null id.
     */
    @JvmStatic external fun annotations(handle: Long, index: Int): Array<Any?>

    /**
     * [annotations] with the bytes of every file attachment left empty (its name and media type are still there), so a page listed for
     * display does not copy its voice comments' audio into the heap (R05-014). [attachmentOf] reads one when it is needed.
     */
    @JvmStatic external fun annotationsWithoutAttachments(handle: Long, index: Int): Array<Any?>

    /** The bytes of the file attachment annotation [id] on page [index]; an empty array when it carries none, null when it cannot be read. */
    @JvmStatic external fun attachmentOf(handle: Long, index: Int, id: Int): ByteArray?

    /** A new annotation of [type] (a pdf subtype number) on page [index]; its object number, or 0 when MuPDF refuses. */
    @JvmStatic external fun create(handle: Long, index: Int, type: Int): Int

    /**
     * States the whole of annotation [id] on page [index]. The arrays are in the layout [annotations] reads: [rect] is four
     * floats, [color] and [interior] are RGB (or empty), [quads] eight floats a quad, [points] two floats a point, [strokes]
     * the points in each ink stroke, [contents] UTF-8. False when the write is refused.
     */
    @JvmStatic external fun apply(
        handle: Long,
        index: Int,
        id: Int,
        type: Int,
        rect: FloatArray,
        color: FloatArray,
        opacity: Float,
        border: Float,
        interior: FloatArray,
        contents: ByteArray,
        quads: FloatArray,
        points: FloatArray,
        strokes: IntArray,
        lineEnding: Int,
        fontSize: Float,
        image: ByteArray,
    ): Boolean

    /**
     * States the review part of annotation [id] on page [index], after [apply]: the line start, the cloud, the dashed border
     * ([dashed], for the kinds with a border line), the callout points
     * ([callout] is two floats a point), the author, the object number of the comment it replies to ([inReplyTo], 0 for none), the
     * review [state] (its index in the Kotlin enum), the URI or page ([linkUri], or [linkPage] when it is -1 for none) of a link,
     * the [stampName] of a standard stamp, and a file attachment's [attachmentName], [attachmentType] and [attachmentBytes]. The
     * bytes are embedded only when the annotation has no file yet. Returns false when MuPDF refuses the write.
     */
    @JvmStatic external fun applyReview(
        handle: Long,
        index: Int,
        id: Int,
        type: Int,
        lineStart: Int,
        cloudy: Boolean,
        dashed: Boolean,
        callout: FloatArray,
        author: ByteArray,
        inReplyTo: Int,
        state: Int,
        linkUri: ByteArray,
        linkPage: Int,
        stampName: ByteArray,
        attachmentName: ByteArray,
        attachmentType: ByteArray,
        attachmentBytes: ByteArray,
    ): Boolean

    /**
     * Whether [applyReview] would accept the review part that goes with annotation [id] on page [index]: its [type], the object number
     * it replies to ([inReplyTo]) and the page a link jumps to ([linkPage], unless [linkUri] is set). It changes nothing. False when the
     * annotation is not on the page or the review would be refused; [lastError] then says why.
     */
    @JvmStatic external fun checkReview(
        handle: Long,
        index: Int,
        id: Int,
        type: Int,
        inReplyTo: Int,
        linkUri: ByteArray,
        linkPage: Int,
    ): Boolean

    /** Removes annotation [id] from page [index]. */
    @JvmStatic external fun remove(handle: Long, index: Int, id: Int): Boolean

    /**
     * Flattens every annotation of the document into its pages (FR-ANN-012): MuPDF bakes each one's appearance into the page
     * content and removes the annotation; links and form fields stay. Returns how many annotations were flattened (0 when there
     * were none), or -1 when MuPDF refused, the error then in lastError.
     */
    @JvmStatic external fun flatten(handle: Long): Int

    /** Writes the changes into the file at [path] (the file the document was opened from), appended incrementally. */
    @JvmStatic external fun saveIncremental(handle: Long, path: String): Boolean

    @JvmStatic external fun hasUnsavedChanges(handle: Long): Boolean

    /** The characters of page [index] with their quads: `[IntArray codePoints, FloatArray quads]`, eight floats a character. */
    @JvmStatic external fun textQuads(handle: Long, index: Int): Array<Any?>
}
