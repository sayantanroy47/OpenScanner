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

    fun flattenTo(handle: Long, path: String): Boolean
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

    override fun flattenTo(handle: Long, path: String): Boolean = NativePdfForms.flattenTo(handle, path)
}
