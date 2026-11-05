// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the AcroForm layer (M4 4.1, FR-FRM-001 to FR-FRM-003). The handle is the reader's handle, so one open document
 * serves the viewer, the annotations and the forms. Geometry is in points from the top-left corner of the page.
 *
 * The functions are called from the document's actor only. The layout of the values is in `mupdf_form_jni.c`;
 * [app.openscanner.engine.pdf.mupdf.viewer.PdfFormCodec] is the Kotlin side of it. [newDocument] and [createWidget] are the corpus
 * generators: the tests build forms with them, and the field designer uses the same widget creation.
 */
internal object NativePdfForms {
    init {
        System.loadLibrary("os_pdf")
    }

    /** The kinds [createWidget] makes, as the native side numbers them. */
    const val KIND_TEXT: Int = 0
    const val KIND_CHECKBOX: Int = 1
    const val KIND_RADIO: Int = 2
    const val KIND_COMBO: Int = 3
    const val KIND_LIST: Int = 4
    const val KIND_SIGNATURE: Int = 5
    const val KIND_BUTTON: Int = 6

    /**
     * Every widget on page [index], `FORM_STRIDE` objects each: id (Int), type (Int, the pdf_widget_type), rect (float[4]), name
     * (byte[]), value (byte[]), options and export values (Object[] of byte[]), selected values (Object[] of byte[]), flags (Int),
     * maximum length (Int), tooltip (byte[]), scripts (Object[4] of byte[] or null, K F V C), checked (Boolean), on-state (byte[]),
     * signed (Boolean) and has-appearance (Boolean). A widget MuPDF cannot read has a null id.
     */
    @JvmStatic external fun widgets(handle: Long, index: Int): Array<Any?>

    /** Sets the text of widget [id] on page [index] and regenerates its appearance. False when MuPDF refuses. */
    @JvmStatic external fun setText(handle: Long, index: Int, id: Int, text: ByteArray): Boolean

    /** Sets the selected values of choice widget [id] on page [index]. */
    @JvmStatic external fun setChoice(handle: Long, index: Int, id: Int, values: Array<ByteArray>): Boolean

    /** Ticks or clears check box or radio button [id] on page [index]. */
    @JvmStatic external fun setChecked(handle: Long, index: Int, id: Int, checked: Boolean): Boolean

    /** The field names of the form's calculation order (`/CO`), in that order. */
    @JvmStatic external fun calculationOrder(handle: Long): Array<Any?>

    /** True when the form is a dynamic XFA form, which only Adobe's XFA engine lays out and fills (A12a-017). */
    @JvmStatic external fun dynamicXfa(handle: Long): Boolean

    /** Clears every field to its default and regenerates every page's appearance. */
    @JvmStatic external fun reset(handle: Long): Boolean

    /** Writes the document with its widgets and annotations baked into the page content, as a complete file at [path]. */
    @JvmStatic external fun flattenTo(handle: Long, path: String): Boolean

    /** Writes a blank document of [pages] pages of the given size to [path]. */
    @JvmStatic external fun newDocument(path: String, pages: Int, widthPt: Float, heightPt: Float): Boolean

    /**
     * Adds a widget of [kind] to page [index] and returns its object number, or 0. [name] is the field's name, [rect] the widget's box
     * (left, top, right, bottom, page-local points), [options] the choice labels, [scripts] four scripts (K, F, V, C) or none, and
     * [onState] the on-state name of a button.
     */
    @JvmStatic external fun createWidget(
        handle: Long,
        index: Int,
        kind: Int,
        name: ByteArray,
        rect: FloatArray,
        flags: Int,
        options: Array<ByteArray>,
        value: ByteArray,
        maxLength: Int,
        tooltip: ByteArray,
        scripts: Array<ByteArray>,
        onState: ByteArray,
    ): Int

    /**
     * Creates a radio group named [name] on page [index], with one option widget per box in [rects] (four floats each) and the on-state
     * name of each in [onStates]. Returns the group's object number, or 0 when MuPDF refuses.
     */
    @JvmStatic external fun createRadioGroup(
        handle: Long,
        index: Int,
        name: ByteArray,
        flags: Int,
        tooltip: ByteArray,
        rects: FloatArray,
        onStates: Array<ByteArray>,
    ): Int

    /**
     * Sets the properties of field [id] on page [index]: its box [rect], name, flags (without the kind bits), tooltip, default value,
     * maximum length, choice options and four scripts (K, F, V, C; empty for none). False when the widget is gone or MuPDF refuses.
     */
    @JvmStatic external fun updateField(
        handle: Long,
        index: Int,
        id: Int,
        name: ByteArray,
        rect: FloatArray,
        flags: Int,
        tooltip: ByteArray,
        defaultValue: ByteArray,
        maxLength: Int,
        options: Array<ByteArray>,
        scripts: Array<ByteArray>,
    ): Boolean

    /** Deletes field [id] on page [index], and its place in the form's fields and calculation order. */
    @JvmStatic external fun deleteField(handle: Long, index: Int, id: Int): Boolean

    /** Puts the widgets of page [index] in the order [ids] gives, the others after them, and marks the page as taken in that order. */
    @JvmStatic external fun setTabOrder(handle: Long, index: Int, ids: IntArray): Boolean

    /** Sets the calculation order of the form to the fields [ids]; an empty array removes it. */
    @JvmStatic external fun setCalculationOrder(handle: Long, ids: IntArray): Boolean

    /** The rectangles and lines page [index] draws, five floats each: kind (0 rectangle, 1 line), then left, top, right, bottom. */
    @JvmStatic external fun drawnBoxes(handle: Long, index: Int): FloatArray
}
