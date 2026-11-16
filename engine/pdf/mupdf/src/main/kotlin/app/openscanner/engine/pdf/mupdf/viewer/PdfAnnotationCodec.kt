// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * One write, in the layout the native `apply` reads (M3 3.3). Its arrays are the native call's own; nothing else holds them.
 */
internal class NativeAnnotationWrite(
    val id: Int,
    val type: Int,
    val rect: FloatArray,
    val color: FloatArray,
    val opacity: Float,
    val border: Float,
    val interior: FloatArray,
    val contents: ByteArray,
    val quads: FloatArray,
    val points: FloatArray,
    val strokes: IntArray,
    val lineEnding: Int,
    val fontSize: Float,
    /** The picture of an image stamp as JPEG bytes, or empty when the write carries no picture. */
    val image: ByteArray = ByteArray(0),
    /** The review part of the write, applied by the native `applyReview` after `apply`. */
    val review: NativeReviewWrite = NativeReviewWrite.NONE,
)

/**
 * The review part of one write (FR-ANN-007 to FR-ANN-013), in the layout the native `applyReview` reads. Text is UTF-8 with no
 * terminator. [state] is the index of the review status; [linkPage] is -1 for none.
 */
internal class NativeReviewWrite(
    val lineStart: Int,
    val cloudy: Boolean,
    /** True for a dashed border; always false for a kind without a border line (FR-ANN-007). */
    val dashed: Boolean,
    val callout: FloatArray,
    val author: ByteArray,
    val inReplyTo: Int,
    val state: Int,
    val linkUri: ByteArray,
    val linkPage: Int,
    val stampName: ByteArray,
    val attachmentName: ByteArray,
    val attachmentType: ByteArray,
    val attachmentBytes: ByteArray,
) {
    companion object {
        /** The review part of a write for an annotation with no review properties. */
        val NONE: NativeReviewWrite = NativeReviewWrite(
            lineStart = 0,
            cloudy = false,
            dashed = false,
            callout = FloatArray(0),
            author = ByteArray(0),
            inReplyTo = 0,
            state = 0,
            linkUri = ByteArray(0),
            linkPage = -1,
            stampName = ByteArray(0),
            attachmentName = ByteArray(0),
            attachmentType = ByteArray(0),
            attachmentBytes = ByteArray(0),
        )
    }
}

/**
 * Turns annotations into the native arrays and the native arrays back into annotations (M3 3.3, FR-ANN-006).
 *
 * Pure Kotlin with no native call, so every layout the native side can produce is covered on the host. A value the native side
 * should never produce (an annotation with no rectangle, a stroke that runs past its points) is dropped or clamped, never read
 * past the end of an array: a PDF that MuPDF can open but whose annotations are odd must still open, and an odd annotation is
 * left alone in the file rather than rewritten.
 */
internal object PdfAnnotationCodec {
    /** The values per annotation in the array `annotations` returns. Must match `ANNOT_STRIDE` in `mupdf_annot_jni.c`. */
    const val STRIDE = 26

    private const val ID = 0
    private const val TYPE = 1
    private const val RECT = 2
    private const val COLOR = 3
    private const val OPACITY = 4
    private const val CONTENTS = 5
    private const val QUADS = 6
    private const val POINTS = 7
    private const val STROKES = 8
    private const val BORDER = 9
    private const val INTERIOR = 10
    private const val LINE_END = 11
    private const val FONT_SIZE = 12
    private const val LINE_START = 13
    private const val CLOUDY = 14
    private const val CALLOUT = 15
    private const val AUTHOR = 16
    private const val IN_REPLY_TO = 17
    private const val STATE = 18
    private const val LINK_URI = 19
    private const val LINK_PAGE = 20
    private const val STAMP_NAME = 21
    private const val ATTACHMENT_NAME = 22
    private const val ATTACHMENT_TYPE = 23
    private const val ATTACHMENT_BYTES = 24
    private const val DASHED = 25

    /** The write that states [annotation] completely. */
    fun encode(annotation: PdfAnnotation): NativeAnnotationWrite {
        val r = annotation.rect
        val quads = FloatArray(8 * annotation.quads.size)
        annotation.quads.forEachIndexed { index, quad ->
            putCorners(quads, 8 * index, quad)
        }
        val points: List<PdfPoint> = if (annotation.kind == AnnotationKind.INK) {
            annotation.strokes.flatten()
        } else {
            annotation.vertices
        }
        val pointValues = FloatArray(2 * points.size)
        points.forEachIndexed { index, point ->
            pointValues[2 * index] = point.x
            pointValues[2 * index + 1] = point.y
        }
        val strokes = if (annotation.kind == AnnotationKind.INK) {
            IntArray(annotation.strokes.size) { annotation.strokes[it].size }
        } else {
            IntArray(0)
        }
        return NativeAnnotationWrite(
            id = annotation.id,
            type = annotation.kind.pdfType,
            rect = floatArrayOf(r.left, r.top, r.right, r.bottom),
            color = rgbOf(annotation.color),
            opacity = annotation.opacity,
            border = annotation.borderWidth,
            interior = annotation.fill?.let { rgbOf(it) } ?: FloatArray(0),
            contents = annotation.contents.toByteArray(Charsets.UTF_8),
            quads = quads,
            points = pointValues,
            strokes = strokes,
            lineEnding = annotation.lineEnding.pdfValue,
            fontSize = annotation.fontSize,
            image = annotation.image?.jpeg ?: ByteArray(0),
            review = reviewOf(annotation),
        )
    }

    /** The review part of [annotation]: its line start, cloud, dashes, callout, author, reply, status, link, stamp and file. */
    private fun reviewOf(annotation: PdfAnnotation): NativeReviewWrite {
        val attachment = annotation.attachment
        val callout = FloatArray(2 * annotation.callout.size)
        annotation.callout.forEachIndexed { index, point ->
            callout[2 * index] = point.x
            callout[2 * index + 1] = point.y
        }
        return NativeReviewWrite(
            lineStart = annotation.lineStart.pdfValue,
            cloudy = annotation.cloudy,
            dashed = annotation.dashed && annotation.kind.hasBorder,
            callout = callout,
            author = annotation.author.toByteArray(Charsets.UTF_8),
            inReplyTo = annotation.inReplyTo,
            state = annotation.status.ordinal,
            linkUri = annotation.linkUri.toByteArray(Charsets.UTF_8),
            linkPage = annotation.linkPage,
            stampName = annotation.stampName.toByteArray(Charsets.UTF_8),
            attachmentName = attachment?.name?.toByteArray(Charsets.UTF_8) ?: ByteArray(0),
            attachmentType = attachment?.mimeType?.toByteArray(Charsets.UTF_8) ?: ByteArray(0),
            attachmentBytes = attachment?.bytes ?: ByteArray(0),
        )
    }

    /**
     * The annotations in [raw] (the native `annotations` array) for page [page]. An entry whose id or kind is missing, or
     * which the app does not write, is left out.
     */
    fun decode(raw: Array<Any?>, page: Int, deferred: ((id: Int) -> () -> ByteArray?)? = null): List<PdfAnnotation> {
        val out = ArrayList<PdfAnnotation>()
        var at = 0
        while (at + STRIDE <= raw.size) {
            decodeOne(raw, at, page, deferred)?.let { out += it }
            at += STRIDE
        }
        return out
    }

    /** The characters of a page from the native `textQuads` array: `[IntArray codes, FloatArray quads]`. */
    fun decodeQuads(raw: Array<Any?>): PdfTextQuads {
        val codes = raw.getOrNull(0) as? IntArray ?: return PdfTextQuads.EMPTY
        val quads = raw.getOrNull(1) as? FloatArray ?: return PdfTextQuads.EMPTY
        if (quads.size != codes.size * 8) return PdfTextQuads.EMPTY
        return PdfTextQuads(codes, quads)
    }

    private fun decodeOne(raw: Array<Any?>, at: Int, page: Int, deferred: ((id: Int) -> () -> ByteArray?)?): PdfAnnotation? {
        val id = (raw[at + ID] as? Int)?.takeIf { it != 0 } ?: return null
        val kind = AnnotationKind.fromPdfType(raw[at + TYPE] as? Int ?: return null) ?: return null
        val box = raw[at + RECT] as? FloatArray ?: return null
        if (box.size != 4) return null
        val rect = PdfRect(box[0], box[1], box[2], box[3])
        val points = raw[at + POINTS] as? FloatArray ?: FloatArray(0)
        val strokeCounts = raw[at + STROKES] as? IntArray ?: IntArray(0)
        val isInk = kind == AnnotationKind.INK
        return PdfAnnotation(
            id = id,
            page = page,
            kind = kind,
            rect = rect,
            color = colorOf(raw[at + COLOR] as? FloatArray) ?: PdfColor.BLACK,
            opacity = (raw[at + OPACITY] as? Float ?: 1f).clampUnit(),
            borderWidth = (raw[at + BORDER] as? Float ?: PdfAnnotation.DEFAULT_BORDER_WIDTH).coerceAtLeast(0f),
            fill = colorOf(raw[at + INTERIOR] as? FloatArray),
            contents = (raw[at + CONTENTS] as? ByteArray)?.toString(Charsets.UTF_8).orEmpty(),
            quads = quadsOf(raw[at + QUADS] as? FloatArray),
            strokes = if (isInk) strokesOf(points, strokeCounts) else emptyList(),
            vertices = if (isInk) emptyList() else pointsOf(points),
            lineEnding = PdfLineEnding.fromPdfValue(raw[at + LINE_END] as? Int ?: 0),
            fontSize = (raw[at + FONT_SIZE] as? Float ?: PdfAnnotation.DEFAULT_FONT_SIZE).coerceAtLeast(0f),
            lineStart = PdfLineEnding.fromPdfValue(raw[at + LINE_START] as? Int ?: 0),
            cloudy = raw[at + CLOUDY] as? Int == 1,
            callout = calloutOf(raw[at + CALLOUT] as? FloatArray),
            author = utf8(raw[at + AUTHOR] as? ByteArray),
            inReplyTo = (raw[at + IN_REPLY_TO] as? Int ?: 0).coerceAtLeast(0),
            status = ReviewStatus.entries.getOrElse(raw[at + STATE] as? Int ?: 0) { ReviewStatus.NONE },
            linkUri = utf8(raw[at + LINK_URI] as? ByteArray),
            linkPage = (raw[at + LINK_PAGE] as? Int ?: -1).coerceAtLeast(-1),
            stampName = utf8(raw[at + STAMP_NAME] as? ByteArray),
            attachment = attachmentOf(
                name = utf8(raw[at + ATTACHMENT_NAME] as? ByteArray),
                type = utf8(raw[at + ATTACHMENT_TYPE] as? ByteArray),
                bytes = raw[at + ATTACHMENT_BYTES] as? ByteArray,
                load = if (kind == AnnotationKind.FILE_ATTACHMENT) deferred?.invoke(id) else null,
            ),
            dashed = kind.hasBorder && raw[at + DASHED] as? Int == 1,
        )
    }

    /** The callout's leader points from native floats, two a point; a callout that is not two or three points is none. */
    private fun calloutOf(values: FloatArray?): List<PdfPoint> {
        if (values == null) return emptyList()
        val points = pointsOf(values)
        return if (points.size in 2..3) points else emptyList()
    }

    /** UTF-8 text from native bytes; a missing array is the empty text. */
    private fun utf8(bytes: ByteArray?): String = bytes?.toString(Charsets.UTF_8).orEmpty()

    /**
     * The file a file attachment carries, when it has a name and bytes. A listing made without the bytes ([load] given) carries a
     * [PdfAttachment.deferred] that reads them when they are first asked for. Otherwise a comment whose audio the native side did not
     * read keeps its place and text, and has no attachment.
     */
    private fun attachmentOf(name: String, type: String, bytes: ByteArray?, load: (() -> ByteArray?)?): PdfAttachment? {
        if (name.isBlank()) return null
        if (bytes != null && bytes.isNotEmpty()) return PdfAttachment(name = name, mimeType = type, bytes = bytes)
        if (load != null) return PdfAttachment.deferred(name = name, mimeType = type, load = load)
        return null
    }

    /** A colour from the native components: none, gray (1), RGB (3) or CMYK (4). Null when there is no usable colour. */
    internal fun colorOf(values: FloatArray?): PdfColor? {
        if (values == null) return null
        return when (values.size) {
            1 -> {
                gray(values[0])
            }

            3 -> {
                PdfColor(values[0].clampUnit(), values[1].clampUnit(), values[2].clampUnit())
            }

            4 -> {
                val c = values[0].clampUnit()
                val m = values[1].clampUnit()
                val y = values[2].clampUnit()
                val k = values[3].clampUnit()
                PdfColor((1 - c) * (1 - k), (1 - m) * (1 - k), (1 - y) * (1 - k))
            }

            else -> {
                null
            }
        }
    }

    private fun gray(value: Float): PdfColor {
        val v = value.clampUnit()
        return PdfColor(v, v, v)
    }

    private fun rgbOf(color: PdfColor): FloatArray = floatArrayOf(color.red, color.green, color.blue)

    private fun quadsOf(values: FloatArray?): List<PdfQuad> {
        if (values == null) return emptyList()
        return (0 until values.size / 8).map { index ->
            val at = 8 * index
            PdfQuad(
                upperLeft = PdfPoint(values[at], values[at + 1]),
                upperRight = PdfPoint(values[at + 2], values[at + 3]),
                lowerLeft = PdfPoint(values[at + 4], values[at + 5]),
                lowerRight = PdfPoint(values[at + 6], values[at + 7]),
            )
        }
    }

    private fun pointsOf(values: FloatArray): List<PdfPoint> =
        (0 until values.size / 2).map { PdfPoint(values[2 * it], values[2 * it + 1]) }

    /** Splits the ink points into strokes by the count of each stroke. A count that runs past the points is cut short. */
    private fun strokesOf(values: FloatArray, counts: IntArray): List<List<PdfPoint>> {
        val all = pointsOf(values)
        var at = 0
        val strokes = ArrayList<List<PdfPoint>>(counts.size)
        for (count in counts) {
            if (count <= 0 || at + count > all.size) break
            strokes += all.subList(at, at + count).toList()
            at += count
        }
        return strokes
    }

    private fun putCorners(into: FloatArray, at: Int, quad: PdfQuad) {
        val corners = listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight)
        corners.forEachIndexed { corner, point ->
            into[at + 2 * corner] = point.x
            into[at + 2 * corner + 1] = point.y
        }
    }

    private fun Float.clampUnit(): Float = if (isNaN()) 0f else coerceIn(0f, 1f)
}
