// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A pyramidal Lucas-Kanade tracker for the four corners of a page (M1 1.3-09).
 *
 * Each corner is followed independently from the previous frame to the next by finding the small shift that
 * makes a window around it match, coarse to fine over a three-level pyramid so a quick pan is still within reach
 * of the first level. Then three checks decide whether to believe the result:
 *
 * 1. **Forward-backward.** Each corner is tracked back to the previous frame; if it does not land where it
 *    started, the match was a coincidence, and the page is called lost.
 * 2. **Texture.** A window with no gradient cannot be matched at all, which is a wall or a blank margin.
 * 3. **Shape.** The four moved corners must still be a convex quad whose sides did not change length by more
 *    than a third, because a page does not do that in 33 ms.
 *
 * It is pure Kotlin on the luminance plane: at the analysis resolution four 15-pixel windows cost far less than
 * the pyramid copy, so there is nothing for a native library to win here.
 */
class LkQuadTracker(
    private val halfWindow: Int = 7,
    private val levels: Int = 3,
    private val iterations: Int = 14,
    /** The largest forward-backward disagreement, in full-resolution pixels, that is still believed. */
    private val maxRoundTripError: Float = 1.5f,
) : FrameTracker {
    private var previous: Pyramid? = null
    private var quad: Quad? = null

    /**
     * The pyramid of a frame that is no longer needed, kept so the next frame is written into its planes. A pyramid is
     * about 1.6 MB of floats at the analysis size, and the tracker builds one per frame, so reusing two buffers in turn
     * keeps a 30 fps viewfinder from producing that much garbage every frame.
     */
    private var spare: Pyramid? = null

    /** One window's template and gradients, reused by every point, level and frame instead of allocated per point. */
    private val windowSize = (2 * halfWindow + 1) * (2 * halfWindow + 1)
    private val template = FloatArray(windowSize)
    private val ixs = FloatArray(windowSize)
    private val iys = FloatArray(windowSize)

    override fun reset(frame: LumaImage, quad: Quad) {
        val old = previous
        previous = pyramidOf(frame)
        if (old != null) spare = old
        this.quad = quad
    }

    override fun clear() {
        previous?.let { spare = it }
        previous = null
        quad = null
    }

    /** The pyramid of [frame], built in the spare planes when they are the right size. */
    private fun pyramidOf(frame: LumaImage): Pyramid {
        val reused = spare?.takeIf { it.width == frame.width && it.height == frame.height && it.depth == levels }
        spare = null
        return (reused ?: Pyramid(frame.width, frame.height, levels)).also { it.load(frame) }
    }

    override fun track(frame: LumaImage): Quad? {
        val before = previous ?: return null
        val last = quad ?: return null
        if (before.width != frame.width || before.height != frame.height) {
            clear()
            return null
        }
        val after = pyramidOf(frame)
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        val moved = ArrayList<Point>(4)
        for (corner in last.points) {
            val start = Point(corner.x * w, corner.y * h)
            val forward = trackPoint(before, after, start) ?: return lost()
            val back = trackPoint(after, before, forward) ?: return lost()
            if (hypot(back.x - start.x, back.y - start.y) > maxRoundTripError) return lost()
            moved += Point(forward.x / w, forward.y / h)
        }
        val result = Quad(moved[0], moved[1], moved[2], moved[3])
        if (!isSane(last, result)) return lost()
        spare = before
        previous = after
        quad = result
        return result
    }

    private fun lost(): Quad? {
        clear()
        return null
    }

    /** Pyramidal LK for one point; null when the window leaves the image or has no texture. */
    private fun trackPoint(from: Pyramid, to: Pyramid, start: Point): Point? {
        var gx = 0f
        var gy = 0f
        for (level in from.levels.size - 1 downTo 0) {
            val scale = 1f / (1 shl level)
            val px = start.x * scale
            val py = start.y * scale
            val src = from.levels[level]
            val dst = to.levels[level]
            val n = windowSize
            var gxx = 0f
            var gxy = 0f
            var gyy = 0f
            var k = 0
            for (dy in -halfWindow..halfWindow) {
                for (dx in -halfWindow..halfWindow) {
                    val x = px + dx
                    val y = py + dy
                    if (!src.contains(x, y, 1f)) return null
                    template[k] = src.sample(x, y)
                    val ix = (src.sample(x + 1f, y) - src.sample(x - 1f, y)) * 0.5f
                    val iy = (src.sample(x, y + 1f) - src.sample(x, y - 1f)) * 0.5f
                    ixs[k] = ix
                    iys[k] = iy
                    gxx += ix * ix
                    gxy += ix * iy
                    gyy += iy * iy
                    k++
                }
            }
            val det = gxx * gyy - gxy * gxy
            // The smaller eigenvalue of G must clear a floor, or the window slides along an edge or sits on nothing.
            val trace = gxx + gyy
            val minEigen = (trace - kotlin.math.sqrt(maxOf(0f, trace * trace - 4f * det))) / 2f
            if (minEigen / n < MIN_EIGEN_PER_PIXEL || det < 1e-6f) return null

            var vx = 0f
            var vy = 0f
            for (iteration in 0 until iterations) {
                var bx = 0f
                var by = 0f
                k = 0
                for (dy in -halfWindow..halfWindow) {
                    for (dx in -halfWindow..halfWindow) {
                        val x = px + dx + gx + vx
                        val y = py + dy + gy + vy
                        if (!dst.contains(x, y, 0f)) return null
                        val diff = template[k] - dst.sample(x, y)
                        bx += diff * ixs[k]
                        by += diff * iys[k]
                        k++
                    }
                }
                val ux = (gyy * bx - gxy * by) / det
                val uy = (gxx * by - gxy * bx) / det
                vx += ux
                vy += uy
                if (abs(ux) < EPSILON && abs(uy) < EPSILON) break
            }
            gx += vx
            gy += vy
            if (level > 0) {
                gx *= 2f
                gy *= 2f
            }
        }
        return Point(start.x + gx, start.y + gy)
    }

    private fun isSane(before: Quad, after: Quad): Boolean {
        val a = before.points
        val b = after.points
        for (i in 0 until 4) {
            val lengthBefore = hypot(a[(i + 1) % 4].x - a[i].x, a[(i + 1) % 4].y - a[i].y)
            val lengthAfter = hypot(b[(i + 1) % 4].x - b[i].x, b[(i + 1) % 4].y - b[i].y)
            if (lengthBefore < 1e-4f || lengthAfter < 1e-4f) return false
            val ratio = lengthAfter / lengthBefore
            if (ratio < 0.67f || ratio > 1.5f) return false
        }
        var sign = 0
        for (i in 0 until 4) {
            val p = b[i]
            val q = b[(i + 1) % 4]
            val r = b[(i + 2) % 4]
            val cross = (q.x - p.x) * (r.y - q.y) - (q.y - p.y) * (r.x - q.x)
            val s = if (cross > 0) 1 else -1
            if (sign == 0) {
                sign = s
            } else if (s != sign) {
                return false
            }
        }
        return true
    }

    /** Float copies of a frame at successively halved sizes, allocated once for a frame size and refilled by [load]. */
    private class Pyramid(val width: Int, val height: Int, val depth: Int) {
        val levels: List<Plane>

        init {
            val all = arrayListOf(Plane(width, height, FloatArray(width * height)))
            while (all.size < depth && all.last().canHalve()) {
                val last = all.last()
                all += Plane(last.width / 2, last.height / 2, FloatArray((last.width / 2) * (last.height / 2)))
            }
            levels = all
        }

        fun load(frame: LumaImage) {
            val base = levels[0].data
            val luminance = frame.luminance
            for (index in 0 until width * height) base[index] = (luminance[index].toInt() and 0xFF).toFloat()
            for (level in 1 until levels.size) levels[level - 1].halveInto(levels[level])
        }
    }

    private class Plane(val width: Int, val height: Int, val data: FloatArray) {
        fun contains(x: Float, y: Float, margin: Float) =
            x >= margin && y >= margin && x <= width - 1 - margin && y <= height - 1 - margin

        fun sample(x: Float, y: Float): Float {
            val x0 = floor(x).toInt().coerceIn(0, width - 2)
            val y0 = floor(y).toInt().coerceIn(0, height - 2)
            val fx = (x - x0).coerceIn(0f, 1f)
            val fy = (y - y0).coerceIn(0f, 1f)
            val i = y0 * width + x0
            val top = data[i] + (data[i + 1] - data[i]) * fx
            val bottom = data[i + width] + (data[i + width + 1] - data[i + width]) * fx
            return top + (bottom - top) * fy
        }

        fun canHalve(): Boolean = width >= MIN_LEVEL_SIZE * 2 && height >= MIN_LEVEL_SIZE * 2

        /** Writes this plane's 2x2 box average into [target], which is half this size. */
        fun halveInto(target: Plane) {
            val w = target.width
            val h = target.height
            val out = target.data
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = (2 * y) * width + 2 * x
                    out[y * w + x] = (data[i] + data[i + 1] + data[i + width] + data[i + width + 1]) * 0.25f
                }
            }
        }
    }

    private companion object {
        const val EPSILON = 0.01f
        const val MIN_LEVEL_SIZE = 24

        /** Mean squared gradient below which a window carries no usable texture, on a 0-255 scale. */
        const val MIN_EIGEN_PER_PIXEL = 4f
    }
}
