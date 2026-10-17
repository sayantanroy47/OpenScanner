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
     * interior colour (float[n]), line ending (Int), font size (Float). An annotation MuPDF cannot read has a null id.
     */
    @JvmStatic external fun annotations(handle: Long, index: Int): Array<Any?>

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

    /** Removes annotation [id] from page [index]. */
    @JvmStatic external fun remove(handle: Long, index: Int, id: Int): Boolean

    /** Writes the changes into the file at [path] (the file the document was opened from), appended incrementally. */
    @JvmStatic external fun saveIncremental(handle: Long, path: String): Boolean

    @JvmStatic external fun hasUnsavedChanges(handle: Long): Boolean

    /** The characters of page [index] with their quads: `[IntArray codePoints, FloatArray quads]`, eight floats a character. */
    @JvmStatic external fun textQuads(handle: Long, index: Int): Array<Any?>
}
