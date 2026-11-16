// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A rectangle in PDF user space: lower-left and upper-right corners. */
data class Box(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0

    /** Whether the box has a positive area, so a region of it can be drawn. */
    val isUsable: Boolean get() = width > 0f && height > 0f
}

/**
 * A 2-D affine transform in the PDF matrix layout `[a b c d e f]`: a point `(x, y)` maps to
 * `(a*x + c*y + e, b*x + d*y + f)`, which is the convention of the `cm` operator and of MuPDF.
 *
 * [then] composes two transforms in reading order: `a.then(b)` applies `a` first and `b` second.
 */
data class Affine(
    val a: Float = 1f,
    val b: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val e: Float = 0f,
    val f: Float = 0f,
) {
    /** Applies this transform first, then [next]. */
    fun then(next: Affine): Affine = Affine(
        a = a * next.a + b * next.c,
        b = a * next.b + b * next.d,
        c = c * next.a + d * next.c,
        d = c * next.b + d * next.d,
        e = e * next.a + f * next.c + next.e,
        f = e * next.b + f * next.d + next.f,
    )

    /** The image of the point ([x], [y]). */
    fun apply(x: Float, y: Float): Pair<Float, Float> = Pair(a * x + c * y + e, b * x + d * y + f)

    /** The operands of a `cm` operator for this transform, separated by single spaces. */
    fun toCm(): String = listOf(a, b, c, d, e, f).joinToString(" ") { Numbers.format(it) }

    companion object {
        val IDENTITY = Affine()

        fun translate(tx: Float, ty: Float): Affine = Affine(e = tx, f = ty)

        fun scale(sx: Float, sy: Float): Affine = Affine(a = sx, d = sy)

        /** A counter-clockwise turn by [degrees], the sense the PDF `cm` operator uses. */
        fun rotate(degrees: Float): Affine {
            val radians = Math.toRadians(degrees.toDouble())
            val s = sin(radians).toFloat()
            val c = cos(radians).toFloat()
            return Affine(a = c, b = s, c = -s, d = c)
        }

        /** The transform that maps the box [from] onto the box [to], stretching each axis. */
        fun stretch(from: Box, to: Box): Affine {
            val sx = to.width / from.width
            val sy = to.height / from.height
            return translate(-from.x0, -from.y0).then(scale(sx, sy)).then(translate(to.x0, to.y0))
        }
    }
}

/** How a source is fitted into a destination box (N-up cells, overlays). */
enum class FitMode {
    /** Scaled to fit inside the destination, keeping its aspect ratio, and centred in it. */
    FIT,

    /** Scaled to cover the destination, keeping its aspect ratio, and centred; the overflow is cropped by the box. */
    FILL,

    /** Stretched to the destination's width and height. */
    STRETCH,

    /** Kept at its own size, with its lower-left corner at the destination's lower-left corner. */
    ORIGINAL,
}

/** Rotation of a page as its `/Rotate` entry gives it, in quarter turns clockwise. */
object PageGeometry {
    /** The displayed size of a page whose stored box is [box] and whose `/Rotate` is [rotation]. */
    fun displayedSize(box: Box, rotation: Int): Pair<Float, Float> =
        if (normalise(rotation) == 90 || normalise(rotation) == 270) {
            Pair(box.height, box.width)
        } else {
            Pair(box.width, box.height)
        }

    /**
     * The transform that takes a page's stored box to the box it is displayed in, so that the displayed page starts at (0, 0).
     * [rotation] is turned clockwise, the way a viewer shows `/Rotate`.
     */
    fun displayTransform(box: Box, rotation: Int): Affine {
        val w = box.width
        val h = box.height
        val origin = Affine.translate(-box.x0, -box.y0)
        return when (normalise(rotation)) {
            90 -> origin.then(Affine(a = 0f, b = -1f, c = 1f, d = 0f, e = 0f, f = w))
            180 -> origin.then(Affine(a = -1f, b = 0f, c = 0f, d = -1f, e = w, f = h))
            270 -> origin.then(Affine(a = 0f, b = 1f, c = -1f, d = 0f, e = h, f = 0f))
            else -> origin
        }
    }

    /**
     * The transform that fits [source] into [target] by [mode]. A placed page is fitted from its displayed frame, which is the
     * box [displayedSize] gives from (0, 0): the writer turns the page into that frame itself (see [displayTransform]).
     */
    fun fit(source: Box, target: Box, mode: FitMode): Affine {
        if (!source.isUsable || !target.isUsable) return Affine.IDENTITY
        return when (mode) {
            FitMode.STRETCH -> {
                Affine.stretch(source, target)
            }

            FitMode.ORIGINAL -> {
                Affine.translate(target.x0 - source.x0, target.y0 - source.y0)
            }

            FitMode.FIT, FitMode.FILL -> {
                val sx = target.width / source.width
                val sy = target.height / source.height
                val s = if (mode == FitMode.FIT) min(sx, sy) else maxOf(sx, sy)
                val scaledW = source.width * s
                val scaledH = source.height * s
                val offsetX = target.x0 + (target.width - scaledW) / 2f
                val offsetY = target.y0 + (target.height - scaledH) / 2f
                Affine.translate(-source.x0, -source.y0)
                    .then(Affine.scale(s, s))
                    .then(Affine.translate(offsetX, offsetY))
            }
        }
    }

    /** Quarter-turn normalised to 0, 90, 180 or 270. */
    fun normalise(rotation: Int): Int =
        ((rotation % FULL_TURN_DEGREES) + FULL_TURN_DEGREES) % FULL_TURN_DEGREES / QUARTER_TURN_DEGREES * QUARTER_TURN_DEGREES

    const val QUARTER_TURN_DEGREES = 90
    const val FULL_TURN_DEGREES = 360
}

/** Formats a PDF number: integers without a fraction, others with up to four decimals and no trailing zeros. */
internal object Numbers {
    fun format(value: Float): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        val rounded = Math.round(value * 10000.0) / 10000.0
        if (rounded == Math.floor(rounded) && Math.abs(rounded) < 1e9) return rounded.toLong().toString()
        return String.format(java.util.Locale.ROOT, "%.4f", rounded).trimEnd('0').trimEnd('.')
    }
}
