// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.mupdf.NativePdfReader

/**
 * The document tools' native calls (M4 4.4): layers, embedded files, fonts and the inspector's facts.
 *
 * A seam of its own, beside [PdfNative], so the reader's existing fake keeps its shape and the tools are tested against a fake
 * of this interface. [JniPdfNativeTools] forwards every call unchanged. Like [PdfNative], calls for one handle come from one
 * thread at a time: the document actor guarantees it.
 */
internal interface PdfNativeTools {
    /** Two objects a layer: its name (String) and whether it is shown (Boolean). */
    fun layers(handle: Long): Array<Any?>

    fun setLayerEnabled(handle: Long, index: Int, enabled: Boolean)

    /** Three objects an embedded file: its file name, its MIME type, and its size (Integer, -1 when unknown). */
    fun attachments(handle: Long): Array<Any?>

    fun attachmentBytes(handle: Long, index: Int): ByteArray?

    /** Three objects a font: its base name, its subtype and whether its program is embedded (Boolean). */
    fun fonts(handle: Long): Array<Any?>

    /** Key and value pairs: a String key, then a String, Integer or Boolean value. */
    fun inspection(handle: Long): Array<Any?>

    fun addAttachment(handle: Long, name: String, mime: String, bytes: ByteArray): Boolean

    fun deleteAttachment(handle: Long, index: Int): Boolean

    fun saveIncremental(handle: Long, path: String): Boolean

    /** The image count, then three objects a font. */
    fun pageUsage(handle: Long, index: Int): Array<Any?>
}

/** The production seam: every call goes straight to the JNI surface. */
internal object JniPdfNativeTools : PdfNativeTools {
    override fun layers(handle: Long): Array<Any?> = NativePdfReader.layers(handle)

    override fun setLayerEnabled(handle: Long, index: Int, enabled: Boolean) =
        NativePdfReader.setLayerEnabled(handle, index, enabled)

    override fun attachments(handle: Long): Array<Any?> = NativePdfReader.attachments(handle)

    override fun attachmentBytes(handle: Long, index: Int): ByteArray? = NativePdfReader.attachmentBytes(handle, index)

    override fun fonts(handle: Long): Array<Any?> = NativePdfReader.fonts(handle)

    override fun inspection(handle: Long): Array<Any?> = NativePdfReader.inspection(handle)

    override fun addAttachment(handle: Long, name: String, mime: String, bytes: ByteArray): Boolean =
        NativePdfReader.addAttachment(handle, name, mime, bytes)

    override fun deleteAttachment(handle: Long, index: Int): Boolean = NativePdfReader.deleteAttachment(handle, index)

    override fun saveIncremental(handle: Long, path: String): Boolean = NativePdfReader.saveIncremental(handle, path)

    override fun pageUsage(handle: Long, index: Int): Array<Any?> = NativePdfReader.pageUsage(handle, index)
}
