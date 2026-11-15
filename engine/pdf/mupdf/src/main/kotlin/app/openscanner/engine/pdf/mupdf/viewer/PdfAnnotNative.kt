// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.mupdf.NativePdfAnnotator

/**
 * The annotation layer's native calls, as the document actor uses them (M3 3.3).
 *
 * Like [PdfNative], this is the seam the host tests use: the document's ordering, its display-list invalidation and its
 * save are tested against a fake of this interface, because the native library cannot run on the JVM. [JniPdfAnnotNative] is
 * the production implementation and forwards every call unchanged.
 *
 * Calls for one handle come from one thread at a time; the document actor guarantees it.
 */
internal interface PdfAnnotNative {
    fun annotations(handle: Long, index: Int): Array<Any?>

    /**
     * As [annotations], with each file attachment's bytes left empty (its name and type still read), so a listing does not copy every
     * voice comment's audio (R05-017). A fake keeps the full listing.
     */
    fun annotationsWithoutAttachments(handle: Long, index: Int): Array<Any?> = annotations(handle, index)

    /** The bytes of file attachment [id] on page [index]; empty when it carries none, null when it cannot be read. */
    fun attachmentOf(handle: Long, index: Int, id: Int): ByteArray? = null

    fun create(handle: Long, index: Int, type: Int): Int

    fun apply(handle: Long, index: Int, write: NativeAnnotationWrite): Boolean

    fun remove(handle: Long, index: Int, id: Int): Boolean

    /** Flattens every annotation of the document into its pages: how many were flattened, or -1 when MuPDF refused. */
    fun flatten(handle: Long): Int

    fun saveIncremental(handle: Long, path: String): Boolean

    fun hasUnsavedChanges(handle: Long): Boolean

    fun textQuads(handle: Long, index: Int): Array<Any?>
}

/** The production seam: every call goes straight to the JNI surface. */
internal object JniPdfAnnotNative : PdfAnnotNative {
    override fun annotations(handle: Long, index: Int): Array<Any?> = NativePdfAnnotator.annotations(handle, index)

    override fun annotationsWithoutAttachments(handle: Long, index: Int): Array<Any?> =
        NativePdfAnnotator.annotationsWithoutAttachments(handle, index)

    override fun attachmentOf(handle: Long, index: Int, id: Int): ByteArray? = NativePdfAnnotator.attachmentOf(handle, index, id)

    override fun create(handle: Long, index: Int, type: Int): Int = NativePdfAnnotator.create(handle, index, type)

    /**
     * States the write, then its review part (FR-ANN-007 to FR-ANN-013). A write is one step for the document: it is refused when
     * either part is refused, and the document then reads the page again.
     *
     * The review part is checked before anything is stated, so a review MuPDF would refuse leaves the geometry where it was (A7b-X02).
     * Only running out of memory can still refuse the review after the geometry is stated.
     */
    override fun apply(handle: Long, index: Int, write: NativeAnnotationWrite): Boolean {
        val review = write.review
        val reviewable = NativePdfAnnotator.checkReview(
            handle = handle,
            index = index,
            id = write.id,
            type = write.type,
            inReplyTo = review.inReplyTo,
            linkUri = review.linkUri,
            linkPage = review.linkPage,
        )
        if (!reviewable) return false
        val stated = NativePdfAnnotator.apply(
            handle = handle,
            index = index,
            id = write.id,
            type = write.type,
            rect = write.rect,
            color = write.color,
            opacity = write.opacity,
            border = write.border,
            interior = write.interior,
            contents = write.contents,
            quads = write.quads,
            points = write.points,
            strokes = write.strokes,
            lineEnding = write.lineEnding,
            fontSize = write.fontSize,
            image = write.image,
        )
        if (!stated) return false
        return NativePdfAnnotator.applyReview(
            handle = handle,
            index = index,
            id = write.id,
            type = write.type,
            lineStart = review.lineStart,
            cloudy = review.cloudy,
            dashed = review.dashed,
            callout = review.callout,
            author = review.author,
            inReplyTo = review.inReplyTo,
            state = review.state,
            linkUri = review.linkUri,
            linkPage = review.linkPage,
            stampName = review.stampName,
            attachmentName = review.attachmentName,
            attachmentType = review.attachmentType,
            attachmentBytes = review.attachmentBytes,
        )
    }

    override fun remove(handle: Long, index: Int, id: Int): Boolean = NativePdfAnnotator.remove(handle, index, id)

    override fun flatten(handle: Long): Int = NativePdfAnnotator.flatten(handle)

    override fun saveIncremental(handle: Long, path: String): Boolean = NativePdfAnnotator.saveIncremental(handle, path)

    override fun hasUnsavedChanges(handle: Long): Boolean = NativePdfAnnotator.hasUnsavedChanges(handle)

    override fun textQuads(handle: Long, index: Int): Array<Any?> = NativePdfAnnotator.textQuads(handle, index)
}
