// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A file the exchange codecs cannot read or write (FR-ANN-012). The message is for the log; the app says it plainly.
 */
class AnnotationExchangeException(message: String) : Exception(message)

/**
 * The height in points of each page, by zero-based page index. The exchange files (XFDF and FDF) place annotations in PDF user
 * space, whose origin is the bottom-left corner, so reading and writing need the height of the page an annotation is on.
 */
typealias PageHeights = (Int) -> Float

/** The names the PDF specification and XFDF give the line endings (the /LE names and the XFDF head and tail names). */
internal object ExchangeNames {
    private val lineEndings: Map<PdfLineEnding, String> = mapOf(
        PdfLineEnding.NONE to "None",
        PdfLineEnding.SQUARE to "Square",
        PdfLineEnding.CIRCLE to "Circle",
        PdfLineEnding.DIAMOND to "Diamond",
        PdfLineEnding.OPEN_ARROW to "OpenArrow",
        PdfLineEnding.CLOSED_ARROW to "ClosedArrow",
        PdfLineEnding.BUTT to "Butt",
        PdfLineEnding.SLASH to "Slash",
    )

    fun lineEndingName(ending: PdfLineEnding): String = lineEndings.getValue(ending)

    fun lineEndingOf(name: String?): PdfLineEnding =
        lineEndings.entries.firstOrNull { it.value == name }?.key ?: PdfLineEnding.NONE

    /** The subtype name the PDF specification gives each kind. */
    fun subtypeName(kind: AnnotationKind): String = when (kind) {
        AnnotationKind.NOTE -> "Text"
        AnnotationKind.FREE_TEXT -> "FreeText"
        AnnotationKind.LINE -> "Line"
        AnnotationKind.RECTANGLE -> "Square"
        AnnotationKind.ELLIPSE -> "Circle"
        AnnotationKind.POLYGON -> "Polygon"
        AnnotationKind.POLYLINE -> "PolyLine"
        AnnotationKind.HIGHLIGHT -> "Highlight"
        AnnotationKind.UNDERLINE -> "Underline"
        AnnotationKind.SQUIGGLY -> "Squiggly"
        AnnotationKind.STRIKE_OUT -> "StrikeOut"
        AnnotationKind.INK -> "Ink"
        AnnotationKind.STAMP -> "Stamp"
        AnnotationKind.LINK -> "Link"
        AnnotationKind.FILE_ATTACHMENT -> "FileAttachment"
    }

    /** The kind for a subtype name, compared without case, or null for a subtype the app does not write. */
    fun kindOfSubtype(name: String?): AnnotationKind? {
        if (name == null) return null
        return AnnotationKind.entries.firstOrNull { subtypeName(it).equals(name, ignoreCase = true) }
    }
}

/**
 * A number as a file writes it: plain decimal with no exponent, in the shortest form that reads back as the same float, so a
 * colour component such as 128/255 survives a round trip. A value that is not finite is written as zero.
 */
internal fun exchangeNumber(value: Float): String {
    if (!value.isFinite()) return "0"
    val whole = value.toLong()
    if (whole.toFloat() == value) return whole.toString()
    return BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
}

/** A colour as the six-digit hex form XFDF uses, `#RRGGBB`. */
internal fun colorHex(color: PdfColor): String =
    "#" +
        listOf(color.red, color.green, color.blue).joinToString("") { channel -> String.format(Locale.ROOT, "%02X", channelValue(channel)) }

private fun channelValue(component: Float): Int = (component * 255f).roundToInt().coerceIn(0, 255)

/** The colour of a `#RRGGBB` text, or null when the text is not one. */
internal fun colorFromHex(text: String?): PdfColor? {
    val digits = text?.removePrefix("#") ?: return null
    if (digits.length != 6 || digits.any { Character.digit(it, 16) < 0 }) return null
    fun part(at: Int): Float = digits.substring(at, at + 2).toInt(16) / 255f
    return PdfColor(part(0), part(2), part(4))
}

/** The bounding rectangle of the points, or an empty rectangle at the origin when there are none. */
internal fun boundsOf(points: List<PdfPoint>): PdfRect {
    if (points.isEmpty()) return PdfRect(0f, 0f, 0f, 0f)
    return PdfRect(
        left = points.minOf { it.x },
        top = points.minOf { it.y },
        right = points.maxOf { it.x },
        bottom = points.maxOf { it.y },
    )
}

/** Clamps a value read from a file into the unit range; a value that is not a number becomes [fallback]. */
internal fun unitOr(value: Float?, fallback: Float): Float = when {
    value == null || value.isNaN() -> fallback
    else -> value.coerceIn(0f, 1f)
}

/** Clamps a read border or size to zero or more; a value that is not a number becomes [fallback]. */
internal fun nonNegativeOr(value: Float?, fallback: Float): Float = when {
    value == null || value.isNaN() || value.isInfinite() -> fallback
    else -> value.coerceAtLeast(0f)
}

/** A colour from read components (each 0 to 1); an empty or short list is null. */
internal fun colorFromComponents(values: List<Float>): PdfColor? {
    if (values.size < 3) return null
    return PdfColor(unitOr(values[0], 0f), unitOr(values[1], 0f), unitOr(values[2], 0f))
}

/** Turns the points of a read file into points in the app's top-left space, given the page height. */
internal fun fromPdfSpace(x: Float, y: Float, pageHeight: Float): PdfPoint = PdfPoint(x, pageHeight - y)

/** The point in PDF user space, for a page of [pageHeight]. */
internal fun toPdfSpace(point: PdfPoint, pageHeight: Float): Pair<Float, Float> = point.x to (pageHeight - point.y)
