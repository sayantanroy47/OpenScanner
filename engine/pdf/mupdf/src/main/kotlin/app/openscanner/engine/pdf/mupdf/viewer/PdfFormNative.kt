// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.mupdf.NativePdfForms

/**
 * The AcroForm layer's native calls, as the document actor uses them (M4 4.1). Like [PdfAnnotNative], this is the seam the host tests
 * use: the document's ordering, its display-list invalidation and the value conversions are tested against a fake, because the native
 * library cannot run on the JVM. [JniPdfFormNative] forwards every call unchanged.
 */
internal interface PdfFormNative {
    fun widgets(handle: Long, index: Int): Array<Any?>

    fun setText(handle: Long, index: Int, id: Int, text: ByteArray): Boolean

    fun setChoice(handle: Long, index: Int, id: Int, values: Array<ByteArray>): Boolean

    fun setChecked(handle: Long, index: Int, id: Int, checked: Boolean): Boolean

    fun calculationOrder(handle: Long): Array<Any?>

    fun reset(handle: Long): Boolean

    /** True when the form is a dynamic XFA form (A12a-017). False by default, so a host fake is a plain AcroForm. */
    fun dynamicXfa(handle: Long): Boolean = false

    fun flattenTo(handle: Long, path: String): Boolean

    fun createWidget(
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

    fun createRadioGroup(
        handle: Long,
        index: Int,
        name: ByteArray,
        flags: Int,
        tooltip: ByteArray,
        rects: FloatArray,
        onStates: Array<ByteArray>,
    ): Int

    fun updateField(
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

    fun deleteField(handle: Long, index: Int, id: Int): Boolean

    fun setTabOrder(handle: Long, index: Int, ids: IntArray): Boolean

    fun setCalculationOrder(handle: Long, ids: IntArray): Boolean

    fun drawnBoxes(handle: Long, index: Int): FloatArray
}

/** The production seam: every call goes straight to the JNI surface. */
internal object JniPdfFormNative : PdfFormNative {
    override fun widgets(handle: Long, index: Int): Array<Any?> = NativePdfForms.widgets(handle, index)

    override fun setText(handle: Long, index: Int, id: Int, text: ByteArray): Boolean = NativePdfForms.setText(handle, index, id, text)

    override fun setChoice(handle: Long, index: Int, id: Int, values: Array<ByteArray>): Boolean =
        NativePdfForms.setChoice(handle, index, id, values)

    override fun setChecked(handle: Long, index: Int, id: Int, checked: Boolean): Boolean =
        NativePdfForms.setChecked(handle, index, id, checked)

    override fun calculationOrder(handle: Long): Array<Any?> = NativePdfForms.calculationOrder(handle)

    override fun reset(handle: Long): Boolean = NativePdfForms.reset(handle)

    override fun dynamicXfa(handle: Long): Boolean = NativePdfForms.dynamicXfa(handle)

    override fun flattenTo(handle: Long, path: String): Boolean = NativePdfForms.flattenTo(handle, path)

    override fun createWidget(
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
    ): Int = NativePdfForms.createWidget(handle, index, kind, name, rect, flags, options, value, maxLength, tooltip, scripts, onState)

    override fun createRadioGroup(
        handle: Long,
        index: Int,
        name: ByteArray,
        flags: Int,
        tooltip: ByteArray,
        rects: FloatArray,
        onStates: Array<ByteArray>,
    ): Int = NativePdfForms.createRadioGroup(handle, index, name, flags, tooltip, rects, onStates)

    override fun updateField(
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
    ): Boolean = NativePdfForms.updateField(handle, index, id, name, rect, flags, tooltip, defaultValue, maxLength, options, scripts)

    override fun deleteField(handle: Long, index: Int, id: Int): Boolean = NativePdfForms.deleteField(handle, index, id)

    override fun setTabOrder(handle: Long, index: Int, ids: IntArray): Boolean = NativePdfForms.setTabOrder(handle, index, ids)

    override fun setCalculationOrder(handle: Long, ids: IntArray): Boolean = NativePdfForms.setCalculationOrder(handle, ids)

    override fun drawnBoxes(handle: Long, index: Int): FloatArray = NativePdfForms.drawnBoxes(handle, index)
}
