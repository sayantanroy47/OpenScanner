// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.mupdf.NativePdfEdit
import app.openscanner.engine.pdf.mupdf.NativePdfReader
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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

    /**
     * Writes the file at [path] again in full, with the objects nothing refers to collected, so what a deletion removed is no longer in the
     * file's earlier revisions (R05-011). Reads the file as it stands on disk, so the document's own incremental save comes first. False when
     * the file cannot be written this way, for instance an encrypted file, which needs its password to be read.
     */
    fun rewriteInFull(path: String): Boolean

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

    override fun rewriteInFull(path: String): Boolean {
        val session = NativePdfEdit.begin()
        if (session == 0L) return false
        val source = File(path)
        // Named so the start-up sweep takes one a killed save leaves beside the document (A7b-022).
        val scratch = File(source.parentFile, "${source.name}.full.tmp")
        try {
            // No password: an encrypted file is refused here, and the caller keeps the document as it is.
            val document = NativePdfEdit.open(session, path, "")
            if (document < 0) return false
            if (NativePdfEdit.writeDocument(session, document, scratch.absolutePath, false) != 0) return false
            RandomAccessFile(scratch, "rw").use { it.fd.sync() }
            Files.move(scratch.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } catch (failure: Exception) {
            return false
        } finally {
            scratch.delete()
            NativePdfEdit.end(session)
        }
    }

    override fun pageUsage(handle: Long, index: Int): Array<Any?> = NativePdfReader.pageUsage(handle, index)
}
