// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.engine.imaging.PixelImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Putting the colour a country asks for behind a person photographed against a plain wall (M1 1.20-02, FR-EDT-020).
 *
 * ## What it does, and what it does not
 *
 * An identity photograph is taken against a plain background by rule, and that is what this relies on: the wall is the part of
 * the picture that **touches the top and the sides and is all one colour** (a wall can shade from one corner to the other, so
 * "one colour" means one that changes slowly). The colour of the wall is taken from the top and side margins; the wall is then
 * every pixel that can be reached from there without crossing an edge and without drifting far from that colour; whatever is not
 * wall is the person. The new colour is laid behind the person with a soft edge, and the old wall's tint is taken out of the
 * pixels at the edge so that no halo is left.
 *
 * This is **classical image processing, not a segmentation model**. It is exact where the wall is plain and the person is not
 * the colour of the wall, and it **refuses** otherwise: a busy background (a bookcase, a street), or a person who fills the
 * frame so there is no wall to see, gives [Failure.NO_PLAIN_BACKGROUND], and the caller says so instead of making a mess. It
 * cannot separate a white shirt from a white wall: where the two meet with no edge between them the wall's colour flows into the
 * shirt. Hair against a wall is treated the same as any other edge, so fine strands are lost to the soft edge.
 */
object BackgroundReplacer {
    enum class Failure { NO_PLAIN_BACKGROUND, NO_SUBJECT }

    sealed interface Result {
        /** [image] with the new background, and how much of the picture was taken for wall (0 to 1). */
        class Replaced(val image: PixelImage, val backgroundShare: Float) : Result

        class Refused(val reason: Failure) : Result
    }

    fun replace(image: PixelImage, newBackground: Int): Result {
        val w = image.width
        val h = image.height
        val margin = max(2, min(w, h) / MARGIN_DIVISOR)
        val wall = wallColour(image, margin) ?: return Result.Refused(Failure.NO_PLAIN_BACKGROUND)
        // A wall that floods the whole picture has leaked into the person (a soft edge, or a skin tone near the wall's): try again
        // with a tighter idea of "the same wall" before giving up, each time allowing a smaller step and less drift.
        var reached = flood(image, wall, margin, EDGE_STEPS[0], DRIFT_LIMITS[0])
        var share = reached.count { it }.toFloat() / (w * h)
        var attempt = 1
        while (share > MAX_WALL_SHARE && attempt < EDGE_STEPS.size) {
            reached = flood(image, wall, margin, EDGE_STEPS[attempt], DRIFT_LIMITS[attempt])
            share = reached.count { it }.toFloat() / (w * h)
            attempt++
        }
        if (share < MIN_WALL_SHARE) return Result.Refused(Failure.NO_PLAIN_BACKGROUND)
        if (share > MAX_WALL_SHARE) return Result.Refused(Failure.NO_SUBJECT)
        val subject = cleaned(reached, w, h)
        return Result.Replaced(composite(image, subject, wall, newBackground), share)
    }

    /** The wall's colour, or null when the margins are not one colour. Internal for its test. */
    internal fun wallColour(image: PixelImage, margin: Int): IntArray? {
        val w = image.width
        val h = image.height
        val histograms = Array(CHANNELS) { IntArray(LEVELS) }
        var count = 0
        fun sample(x: Int, y: Int) {
            histograms[0][image.red(x, y)]++
            histograms[1][image.green(x, y)]++
            histograms[2][image.blue(x, y)]++
            count++
        }
        // The top band, and the two side bands down to the shoulders: below that the person's clothes meet the edge.
        for (y in 0 until margin) for (x in 0 until w step SAMPLE_STEP) sample(x, y)
        for (y in 0 until (h * SIDE_DEPTH).toInt() step SAMPLE_STEP) {
            for (x in 0 until margin) sample(x, y)
            for (x in w - margin until w) sample(x, y)
        }
        if (count == 0) return null
        // The median of each channel: the lowest level at which half the samples have been seen. Stepping past the level
        // that reaches half, as a loop that adds and then moves on does, would put the wall one level too bright.
        val median = IntArray(CHANNELS) { c ->
            var seen = histograms[c][0]
            var level = 0
            while (level < LEVELS - 1 && seen * 2 < count) seen += histograms[c][++level]
            level
        }
        // One colour: most of the margin is near the median. A wall that shades still passes, a bookcase does not.
        var near = 0
        for (y in 0 until margin) {
            for (x in 0 until w step SAMPLE_STEP) if (distance(image, x, y, median) <= WALL_SPREAD) near++
        }
        for (y in 0 until (h * SIDE_DEPTH).toInt() step SAMPLE_STEP) {
            for (x in 0 until margin) if (distance(image, x, y, median) <= WALL_SPREAD) near++
            for (x in w - margin until w) if (distance(image, x, y, median) <= WALL_SPREAD) near++
        }
        return if (near.toFloat() / count >= MIN_PLAIN_MARGIN) median else null
    }

    private fun distance(image: PixelImage, x: Int, y: Int, colour: IntArray): Int =
        abs(image.red(x, y) - colour[0]) + abs(image.green(x, y) - colour[1]) + abs(image.blue(x, y) - colour[2])

    /**
     * The pixels that can be reached from the margins: each step goes to a neighbour that is close to the pixel it came from
     * (no edge crossed) and not far from the wall's colour (no drifting into the clothes).
     */
    private fun flood(image: PixelImage, wall: IntArray, margin: Int, edgeStep: Int, driftLimit: Int): BooleanArray {
        val w = image.width
        val h = image.height
        val reached = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0
        fun seed(x: Int, y: Int) {
            val at = y * w + x
            if (!reached[at] && distance(image, x, y, wall) <= WALL_SPREAD) {
                reached[at] = true
                queue[tail++] = at
            }
        }
        for (y in 0 until margin) for (x in 0 until w) seed(x, y)
        for (y in 0 until (h * SIDE_DEPTH).toInt()) {
            for (x in 0 until margin) seed(x, y)
            for (x in w - margin until w) seed(x, y)
        }
        while (head < tail) {
            val at = queue[head++]
            val x = at % w
            val y = at / w
            val here = at * PixelImage.CHANNELS
            for (n in 0 until NEIGHBOURS) {
                val nx = x + DX[n]
                val ny = y + DY[n]
                if (nx !in 0 until w || ny !in 0 until h) continue
                val next = ny * w + nx
                if (reached[next]) continue
                val there = next * PixelImage.CHANNELS
                val step = abs(channel(image, here) - channel(image, there)) +
                    abs(channel(image, here + 1) - channel(image, there + 1)) +
                    abs(channel(image, here + 2) - channel(image, there + 2))
                if (step <= edgeStep && distance(image, nx, ny, wall) <= driftLimit) {
                    reached[next] = true
                    queue[tail++] = next
                }
            }
        }
        return reached
    }

    private fun channel(image: PixelImage, index: Int): Int = image.rgb[index].toInt() and 0xFF

    /** The subject's mask: not wall, with the specks of texture on the wall taken out. */
    private fun cleaned(reached: BooleanArray, w: Int, h: Int): BooleanArray {
        val subject = BooleanArray(w * h) { !reached[it] }
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        val sizes = ArrayList<Int>()
        for (start in subject.indices) {
            if (!subject[start] || label[start] != 0) continue
            val id = sizes.size + 1
            var top = 0
            stack[top++] = start
            label[start] = id
            var size = 0
            while (top > 0) {
                val at = stack[--top]
                size++
                val x = at % w
                val y = at / w
                for (n in 0 until FOUR) {
                    val nx = x + DX[n]
                    val ny = y + DY[n]
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val next = ny * w + nx
                    if (subject[next] && label[next] == 0) {
                        label[next] = id
                        stack[top++] = next
                    }
                }
            }
            sizes += size
        }
        val largest = sizes.maxOrNull() ?: return subject
        val keep = max((w.toLong() * h * SPECK_SHARE).toInt(), (largest * KEEP_SHARE).toInt())
        for (i in subject.indices) if (subject[i] && sizes[label[i] - 1] < keep) subject[i] = false
        return subject
    }

    /** The picture with the new background behind the subject, softly at the edge and without the old wall's tint on it. */
    private fun composite(image: PixelImage, subject: BooleanArray, wall: IntArray, newBackground: Int): PixelImage {
        val w = image.width
        val h = image.height
        val radius = max(1, min(w, h) / FEATHER_DIVISOR)
        val core = erode(subject, w, h)
        val alpha = feather(core, w, h, radius)
        val out = PixelImage(w, h, ByteArray(w * h * PixelImage.CHANNELS))
        val target = intArrayOf((newBackground shr 16) and 0xFF, (newBackground shr 8) and 0xFF, newBackground and 0xFF)
        for (i in 0 until w * h) {
            val a = alpha[i]
            // At the edge the pixel is part wall. The colour of the subject is taken from the solid subject nearest to it, which is
            // the subject's own colour, for every edge pixel. Only with no solid subject in reach is the wall's share taken out of the pixel
            // instead, and that needs a share large enough to divide by; below the floor the pixel is given the new background's colour, so
            // the old wall is not left as a ring (A12c-313).
            val solid = if (a > 0f && a <= EDGE_CEIL) solidNeighbour(core, w, h, i, radius) else -1
            for (c in 0 until CHANNELS) {
                val source = channel(image, i * PixelImage.CHANNELS + c).toFloat()
                val own = when {
                    a > EDGE_CEIL -> source
                    solid >= 0 -> channel(image, solid * PixelImage.CHANNELS + c).toFloat()
                    a >= EDGE_FLOOR -> ((source - (1f - a) * wall[c]) / a).coerceIn(0f, MAX_LEVEL)
                    else -> target[c].toFloat()
                }
                val value = when {
                    a >= 1f -> source
                    a <= 0f -> target[c].toFloat()
                    else -> a * own + (1f - a) * target[c]
                }
                out.rgb[i * PixelImage.CHANNELS + c] = value.roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * The nearest solid subject pixel to [at] along one of the four directions, within [radius], as its index; -1 when there is none
     * that near. Only the directions are searched, which is cheap and is as near as a feathered edge needs.
     */
    private fun solidNeighbour(core: BooleanArray, w: Int, h: Int, at: Int, radius: Int): Int {
        val x = at % w
        val y = at / w
        var best = -1
        var bestSteps = Int.MAX_VALUE
        for (n in 0 until FOUR) {
            for (step in 1..min(radius, bestSteps - 1)) {
                val nx = x + DX[n] * step
                val ny = y + DY[n] * step
                if (nx !in 0 until w || ny !in 0 until h) break
                val index = ny * w + nx
                if (core[index]) {
                    best = index
                    bestSteps = step
                    break
                }
            }
        }
        return best
    }

    private fun erode(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                out[i] = mask[i] && mask[i - 1] && mask[i + 1] && mask[i - w] && mask[i + w]
            }
        }
        return out
    }

    /**
     * The share of subject pixels in a square window around each pixel, a soft edge for the blend. The share is taken over the window's
     * pixels that lie inside the picture: dividing by the whole window would halve the alpha of a subject pixel on the frame, where the
     * window runs off the picture, and whiten the shoulders' edge in the new background.
     */
    private fun feather(mask: BooleanArray, w: Int, h: Int, radius: Int): FloatArray {
        val rows = FloatArray(w * h)
        for (y in 0 until h) {
            var sum = 0
            for (x in -radius until w) {
                val add = x + radius
                if (add < w && mask[y * w + add]) sum++
                val drop = x - radius - 1
                if (drop >= 0 && mask[y * w + drop]) sum--
                if (x >= 0) rows[y * w + x] = sum.toFloat() / insideWindow(x, w, radius)
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            var sum = 0f
            for (y in -radius until h) {
                val add = y + radius
                if (add < h) sum += rows[add * w + x]
                val drop = y - radius - 1
                if (drop >= 0) sum -= rows[drop * w + x]
                if (y >= 0) out[y * w + x] = (sum / insideWindow(y, h, radius)).coerceIn(0f, 1f)
            }
        }
        return out
    }

    /** How many of the pixels of a window of [radius] around [at] lie inside an axis of [size] pixels. */
    private fun insideWindow(at: Int, size: Int, radius: Int): Int = minOf(size - 1, at + radius) - maxOf(0, at - radius) + 1

    private const val CHANNELS = 3
    private const val LEVELS = 256
    private const val MARGIN_DIVISOR = 25
    private const val SAMPLE_STEP = 2
    private const val SIDE_DEPTH = 0.6f
    private const val WALL_SPREAD = 90
    private const val MIN_PLAIN_MARGIN = 0.6f
    private val EDGE_STEPS = intArrayOf(26, 14, 8)
    private val DRIFT_LIMITS = intArrayOf(70, 48, 34)
    private const val MIN_WALL_SHARE = 0.12f
    private const val MAX_WALL_SHARE = 0.9f
    private const val SPECK_SHARE = 0.004f
    private const val KEEP_SHARE = 0.05f
    private const val FEATHER_DIVISOR = 220
    private const val EDGE_FLOOR = 0.25f
    private const val EDGE_CEIL = 0.999f
    private const val MAX_LEVEL = 255f
    private const val NEIGHBOURS = 4
    private const val FOUR = 4
    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)
}
