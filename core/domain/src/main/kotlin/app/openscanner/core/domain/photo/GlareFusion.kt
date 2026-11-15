// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.photo

import app.openscanner.core.domain.ops.PagePixels
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Taking the glare out of a glossy photograph by combining several shots of it (FR-CAP-022, M1 1.20-01).
 *
 * A print under a lamp shows the lamp as a bright patch, and the patch moves when the print is tilted: in a second shot taken
 * from a slightly different angle the same spot of the picture is clean, and the glare is somewhere else. Combining three or
 * four shots therefore needs three things, which are the three parts of this class.
 *
 * 1. **A glare mask** for each shot: a pixel is glare when it is very bright and nearly colourless (a lamp reflected in a
 *    glossy surface is white; a bright part of the picture itself keeps its colour). The mask is grown by a few pixels and
 *    feathered, because the edge of a reflection is a halo that is paler than the core and not yet white.
 * 2. **Registration**: the shots were taken by hand, so each is slid a little against the first. The slide of each shot is found
 *    by comparing it with the first, coarsely on a small copy and then finely at full size, **ignoring the pixels that are glare in
 *    either** (a patch of white is the one thing in the picture that differs between shots, and would pull the match to
 *    wherever the patches line up). A shot that does not match the first within a tolerance is not the same picture and is
 *    refused. Only a translation is found: tilting the camera a few degrees between shots also turns and rescales the picture,
 *    which this does not correct, so pictures that were shot from very different angles blur where the glare is replaced.
 * 3. **Per-pixel fusion**: where the first shot is clean it is kept exactly, so the result is as sharp as one shot is; where it is
 *    glare, the pixel is taken from the other shots, weighted by how clean each is there, after each is scaled to the first one's
 *    exposure. The change is feathered with the mask so there is no seam.
 *
 * Where **every** shot has glare at the same place nothing can be recovered, and the first shot's pixel stays; [Report] says how
 * much glare is left so the caller can tell the person.
 */
object GlareFusion {
    /** What a fusion did, in shares of the picture's pixels that are glare. */
    class Report(
        /** The share of glare in each shot, before. */
        val glareBefore: List<Float>,
        /** The share of glare in the result. */
        val glareAfter: Float,
        /** How far each shot was slid to meet the first, as (dx, dy) in pixels of the first shot; the first is (0, 0). */
        val shifts: List<Pair<Int, Int>>,
    ) {
        /** How much of the glare the result lost, 0 to 1, against the average shot. */
        val reduction: Float
            get() {
                val before = glareBefore.average().toFloat()
                return if (before <= 0f) 0f else ((before - glareAfter) / before).coerceIn(0f, 1f)
            }
    }

    enum class Failure { NOT_ENOUGH_SHOTS, DIFFERENT_SHAPES, DO_NOT_MATCH }

    sealed interface Result {
        class Fused(val image: PixelImage, val report: Report) : Result

        class Refused(val reason: Failure) : Result
    }

    /** True for a pixel that is glare: bright and (nearly) without colour. */
    fun isGlare(red: Int, green: Int, blue: Int): Boolean {
        val high = max(red, max(green, blue))
        val low = min(red, min(green, blue))
        return high >= GLARE_VALUE && (high - low) * SATURATION_DEN <= high * SATURATION_NUM
    }

    private fun glareAt(rgb: ByteArray, pixel: Int): Boolean =
        isGlare(
            rgb[pixel * 3].toInt() and 0xFF,
            rgb[pixel * 3 + 1].toInt() and 0xFF,
            rgb[pixel * 3 + 2].toInt() and 0xFF,
        )

    /** The share of [image]'s pixels that are glare, 0 to 1. */
    fun glareShare(image: PixelImage): Float {
        var count = 0
        val rgb = image.rgb
        for (i in 0 until image.width * image.height) {
            if (glareAt(rgb, i)) count++
        }
        return count.toFloat() / (image.width * image.height)
    }

    /**
     * [shot] at the size [fuse] works at: no more than [MAX_PIXELS], the same shape. A caller that brings each shot to this size as soon
     * as it is decoded, and lets the full-size one go, holds one full-size picture at a time instead of every shot at full size while
     * the fusion runs (R02-014); [fuse] then uses the shots as they are.
     */
    fun working(shot: PixelImage): PixelImage {
        val pixels = shot.width.toLong() * shot.height
        if (pixels <= MAX_PIXELS) return shot
        val shrink = kotlin.math.sqrt(MAX_PIXELS.toDouble() / pixels)
        return resize(shot, max(1, (shot.width * shrink).toInt()), max(1, (shot.height * shrink).toInt()))
    }

    /** Combines [shots] (at least two, of the same picture, the first being the one to keep where it is clean). */
    fun fuse(shots: List<PixelImage>): Result {
        if (shots.size < 2) return Result.Refused(Failure.NOT_ENOUGH_SHOTS)
        val first = shots.first()
        val ratio = first.width.toFloat() / first.height
        if (shots.any { abs(it.width.toFloat() / it.height / ratio - 1f) > SHAPE_TOLERANCE }) {
            return Result.Refused(Failure.DIFFERENT_SHAPES)
        }
        // Twelve-megapixel shots would need hundreds of megabytes of masks and working pictures at once: the combination is
        // made at no more than [MAX_PIXELS], which is plenty for a print and keeps a phone from running out of memory.
        val shrink = if (first.width.toLong() * first.height > MAX_PIXELS) {
            kotlin.math.sqrt(MAX_PIXELS.toDouble() / (first.width.toLong() * first.height))
        } else {
            1.0
        }
        val w = max(1, (first.width * shrink).toInt())
        val h = max(1, (first.height * shrink).toInt())
        val images = shots.map { if (it.width == w && it.height == h) it else resize(it, w, h) }
        val hard = images.map(::glareMask)
        val reach = max(1, min(w, h) / GROW_DIVISOR)
        // Every shot's soft mask is kept for the whole fusion, so each is held as one byte a pixel: a float plane per shot was four
        // times that, and four shots at the cap added up to the heap a phone does not have. The working planes of the feathering
        // are made once and used for every shot (R02-014): three 24 MB planes a shot were allocated and dropped in turn.
        val scratch = FeatherScratch(w * h)
        val soft = hard.map { feather(it, w, h, reach, scratch) }

        val shifts = ArrayList<Pair<Int, Int>>()
        shifts += 0 to 0
        // The reference's full-size plane is the same for every shot it is matched with: made once, when first needed, and let go
        // as soon as the last shot is matched, before the fusion's own buffers are made.
        var referenceFull: Small? = null
        val reference = { referenceFull ?: fullSize(images[0], hard[0]).also { referenceFull = it } }
        for (i in 1 until images.size) {
            shifts += register(images[0], hard[0], reference, images[i], hard[i])
                ?: return Result.Refused(Failure.DO_NOT_MATCH)
        }
        referenceFull = null
        val gains = (1 until images.size).map { i -> gain(images[0], hard[0], images[i], hard[i], shifts[i]) }

        val out = ByteArray(w * h * 3)
        val sum = FloatArray(3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val at = y * w + x
                val m0 = soft[0].weight(at)
                val mine = images[0].rgb
                val lumaMine = (
                    (mine[at * 3].toInt() and 0xFF) * LUMA_R +
                        (mine[at * 3 + 1].toInt() and 0xFF) * LUMA_G +
                        (mine[at * 3 + 2].toInt() and 0xFF) * LUMA_B
                ) shr LUMA_SHIFT
                // Only glare and the bright halo around it can need replacing: the rest of the first shot is kept as it is.
                if (m0 <= 0f && lumaMine < HALO_FLOOR) {
                    System.arraycopy(mine, at * 3, out, at * 3, 3)
                    continue
                }
                sum[0] = 0f
                sum[1] = 0f
                sum[2] = 0f
                var weight = 0f
                for (i in 1 until images.size) {
                    val sx = x + shifts[i].first
                    val sy = y + shifts[i].second
                    if (sx !in 0 until w || sy !in 0 until h) continue
                    val other = sy * w + sx
                    val clean = 1f - soft[i].weight(other)
                    if (clean <= 0f) continue
                    val g = gains[i - 1]
                    for (c in 0..2) sum[c] += clean * g[c] * (images[i].rgb[other * 3 + c].toInt() and 0xFF)
                    weight += clean
                }
                if (weight <= 0f) {
                    System.arraycopy(mine, at * 3, out, at * 3, 3)
                    continue
                }
                // The halo of a reflection is paler than the picture under it but not white, so no threshold finds it: it is
                // found by being brighter than the other shots show the same place to be.
                val lumaAlt = (sum[0] * LUMA_R + sum[1] * LUMA_G + sum[2] * LUMA_B) / (weight * (1 shl LUMA_SHIFT))
                val excess = ((lumaMine - lumaAlt - EXCESS_FROM) / (EXCESS_TO - EXCESS_FROM)).coerceIn(0f, 1f)
                // How much of the way to the other shots' pixel to go: as far as this shot is glare or brighter than they are,
                // and as far as they are clean.
                val blend = max(m0, excess) * min(1f, weight)
                for (c in 0..2) {
                    val own = mine[at * 3 + c].toInt() and 0xFF
                    val value = own * (1f - blend) + sum[c] / weight * blend
                    out[at * 3 + c] = value.roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        val fused = PixelImage(w, h, out)
        return Result.Fused(fused, Report(images.map(::glareShare), glareShare(fused), shifts))
    }

    // ---- masks --------------------------------------------------------------------------------------------------------

    private fun glareMask(image: PixelImage): BooleanArray {
        val out = BooleanArray(image.width * image.height)
        val rgb = image.rgb
        for (i in out.indices) {
            out[i] = glareAt(rgb, i)
        }
        return out
    }

    /** A soft mask's value at [index], 0 to 1. */
    private fun ByteArray.weight(index: Int): Float = (this[index].toInt() and 0xFF) / 255f

    /** The working planes of [feather], made once per fusion and reused for each shot. */
    private class FeatherScratch(size: Int) {
        val across = IntArray(size)
        val grown = BooleanArray(size)
        val rows = FloatArray(size)
    }

    /** The hard mask grown by [reach] pixels and feathered over the same distance, as a weight 0 to 1, one byte a pixel. */
    private fun feather(hard: BooleanArray, w: Int, h: Int, reach: Int, scratch: FeatherScratch): ByteArray {
        // Grow: a pixel is in when any pixel within `reach` is glare (two separable passes of a running count).
        val across = scratch.across
        for (y in 0 until h) {
            var count = 0
            for (x in -reach until w) {
                val add = x + reach
                if (add < w && hard[y * w + add]) count++
                val drop = x - reach - 1
                if (drop >= 0 && hard[y * w + drop]) count--
                if (x >= 0) across[y * w + x] = count
            }
        }
        val grown = scratch.grown
        for (x in 0 until w) {
            var count = 0
            for (y in -reach until h) {
                val add = y + reach
                if (add < h) count += across[add * w + x]
                val drop = y - reach - 1
                if (drop >= 0) count -= across[drop * w + x]
                if (y >= 0) grown[y * w + x] = count > 0
            }
        }
        // Feather: a box average of the grown mask over the same reach, written straight into the byte mask: no float plane is kept.
        val soft = ByteArray(w * h)
        val rows = scratch.rows
        for (y in 0 until h) {
            var sum = 0f
            for (x in -reach until w) {
                val add = x + reach
                if (add < w && grown[y * w + add]) sum += 1f
                val drop = x - reach - 1
                if (drop >= 0 && grown[y * w + drop]) sum -= 1f
                if (x >= 0) rows[y * w + x] = sum / (2 * reach + 1)
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (y in -reach until h) {
                val add = y + reach
                if (add < h) sum += rows[add * w + x]
                val drop = y - reach - 1
                if (drop >= 0) sum -= rows[drop * w + x]
                if (y >= 0) {
                    val at = y * w + x
                    // The feathered edge never gives back what the hard mask already covers.
                    val weight = if (hard[at]) 1f else (sum / (2 * reach + 1)).coerceIn(0f, 1f)
                    soft[at] = (weight * 255f).roundToInt().toByte()
                }
            }
        }
        return soft
    }

    // ---- registration -------------------------------------------------------------------------------------------------

    private class Small(val grey: FloatArray, val ok: BooleanArray, val w: Int, val h: Int, val scale: Int)

    private fun small(image: PixelImage, hard: BooleanArray, scale: Int): Small {
        val sw = max(1, image.width / scale)
        val sh = max(1, image.height / scale)
        val grey = FloatArray(sw * sh)
        val ok = BooleanArray(sw * sh)
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                var sum = 0
                var n = 0
                var bad = false
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        val px = min(image.width - 1, x * scale + dx)
                        val py = min(image.height - 1, y * scale + dy)
                        sum += image.grey(px, py)
                        n++
                        if (hard[py * image.width + px]) bad = true
                    }
                }
                grey[y * sw + x] = sum.toFloat() / n
                ok[y * sw + x] = !bad
            }
        }
        return Small(normalised(grey, ok), ok, sw, sh, scale)
    }

    /**
     * [grey] with the mean of the trusted pixels taken off and the spread scaled to [SPREAD], so that two shots of one picture
     * at different exposures agree (a gain and an offset are the commonest differences between hand-held shots).
     */
    private fun normalised(grey: FloatArray, ok: BooleanArray): FloatArray {
        var sum = 0.0
        var n = 0
        for (i in grey.indices) {
            if (ok[i]) {
                sum += grey[i]
                n++
            }
        }
        if (n == 0) return grey
        val mean = sum / n
        var square = 0.0
        for (i in grey.indices) if (ok[i]) square += (grey[i] - mean) * (grey[i] - mean)
        val spread = kotlin.math.sqrt(square / n).coerceAtLeast(1.0)
        val scale = (SPREAD / spread).toFloat()
        // In place: a second full-size float plane per shot was 24 MB at the cap for nothing (R02-014).
        val offset = mean.toFloat()
        for (i in grey.indices) grey[i] = (grey[i] - offset) * scale
        return grey
    }

    private fun fullSize(image: PixelImage, hard: BooleanArray): Small {
        val ok = BooleanArray(image.width * image.height) { !hard[it] }
        val grey = FloatArray(ok.size)
        val bytes = PagePixels.grey(image)
        for (i in grey.indices) grey[i] = (bytes[i].toInt() and 0xFF).toFloat()
        return Small(normalised(grey, ok), ok, image.width, image.height, 1)
    }

    /**
     * The slide, as (dx, dy) in [other]'s pixels per [reference]'s, that makes them best agree: the pixel of [other] at
     * `(x + dx, y + dy)` is the pixel of [reference] at `(x, y)`. Null when no slide within the search agrees well enough.
     */
    private fun register(
        reference: PixelImage,
        referenceHard: BooleanArray,
        /** [reference]'s full-size plane, shared between the shots so it is built once per fusion rather than once per shot. */
        referenceFull: () -> Small,
        other: PixelImage,
        otherHard: BooleanArray,
    ): Pair<Int, Int>? {
        val scale = max(1, max(reference.width, reference.height) / COARSE_EDGE)
        val a = small(reference, referenceHard, scale)
        val b = small(other, otherHard, scale)
        val range = max(MIN_SEARCH, (min(a.w, a.h) * SEARCH_SHARE).toInt())
        var best = Double.MAX_VALUE
        var bx = 0
        var by = 0
        val costs = ArrayList<Double>()
        for (dy in -range..range) {
            for (dx in -range..range) {
                val cost = cost(a, b, dx, dy, 1) ?: continue
                costs += cost
                if (cost < best) {
                    best = cost
                    bx = dx
                    by = dy
                }
            }
        }
        if (best == Double.MAX_VALUE) return null
        // A real match is a sharp valley: the best slide agrees much better than the typical one. Two pictures of nothing in
        // common (or a flat wall) have no valley, and sliding them proves nothing.
        costs.sort()
        if (best > costs[costs.size / 2] * VALLEY) return null
        // Refine at full size around the coarse answer, on a grid of every few pixels.
        val full = referenceFull()
        val fullOther = fullSize(other, otherHard)
        var fx = bx * scale
        var fy = by * scale
        var fineBest = Double.MAX_VALUE
        for (dy in (by * scale - scale)..(by * scale + scale)) {
            for (dx in (bx * scale - scale)..(bx * scale + scale)) {
                val cost = cost(full, fullOther, dx, dy, FINE_STEP) ?: continue
                if (cost < fineBest) {
                    fineBest = cost
                    fx = dx
                    fy = dy
                }
            }
        }
        if (fineBest == Double.MAX_VALUE || fineBest > MAX_COST) return null
        return fx to fy
    }

    /** The mean grey difference over the pixels both pictures can be trusted at, or null when too few overlap. */
    private fun cost(a: Small, b: Small, dx: Int, dy: Int, step: Int): Double? {
        var total = 0.0
        var n = 0
        var possible = 0
        val x0 = max(0, -dx)
        val x1 = min(a.w, b.w - dx)
        val y0 = max(0, -dy)
        val y1 = min(a.h, b.h - dy)
        if (x1 <= x0 || y1 <= y0) return null
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                possible++
                val ia = y * a.w + x
                val ib = (y + dy) * b.w + (x + dx)
                if (a.ok[ia] && b.ok[ib]) {
                    total += abs(a.grey[ia] - b.grey[ib])
                    n++
                }
                x += step
            }
            y += step
        }
        if (n < MIN_VALID_SHARE * a.w * a.h / (step * step) || possible == 0) return null
        return total / n
    }

    /** The per-channel factor that brings [other] to [reference]'s exposure, from the pixels that are clean in both. */
    private fun gain(
        reference: PixelImage,
        referenceHard: BooleanArray,
        other: PixelImage,
        otherHard: BooleanArray,
        shift: Pair<Int, Int>,
    ): FloatArray {
        val sumReference = LongArray(3)
        val sumOther = LongArray(3)
        var n = 0
        var y = 0
        while (y < reference.height) {
            val sy = y + shift.second
            if (sy in 0 until other.height) {
                var x = 0
                while (x < reference.width) {
                    val sx = x + shift.first
                    val clean = sx in 0 until other.width &&
                        !referenceHard[y * reference.width + x] &&
                        !otherHard[sy * other.width + sx]
                    if (clean) {
                        for (c in 0..2) {
                            sumReference[c] += reference.rgb[(y * reference.width + x) * 3 + c].toInt() and 0xFF
                            sumOther[c] += other.rgb[(sy * other.width + sx) * 3 + c].toInt() and 0xFF
                        }
                        n++
                    }
                    x += GAIN_STEP
                }
            }
            y += GAIN_STEP
        }
        return FloatArray(3) { c ->
            if (n < MIN_GAIN_SAMPLES || sumOther[c] == 0L) {
                1f
            } else {
                (sumReference[c].toFloat() / sumOther[c]).coerceIn(MIN_GAIN, MAX_GAIN)
            }
        }
    }

    private fun resize(source: PixelImage, w: Int, h: Int): PixelImage {
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * source.height / h - 0.5f).coerceIn(0f, source.height - 1f)
            val y0 = fy.toInt()
            val y1 = min(source.height - 1, y0 + 1)
            val ty = fy - y0
            val rgb = source.rgb
            val row0 = y0 * source.width
            val row1 = y1 * source.width
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * source.width / w - 0.5f).coerceIn(0f, source.width - 1f)
                val x0 = fx.toInt()
                val x1 = min(source.width - 1, x0 + 1)
                val tx = fx - x0
                // Indexed directly rather than through a local function per channel: this runs for every pixel of every shot.
                val a = (row0 + x0) * 3
                val b = (row0 + x1) * 3
                val d = (row1 + x0) * 3
                val e = (row1 + x1) * 3
                for (c in 0..2) {
                    val top = (rgb[a + c].toInt() and 0xFF) * (1 - tx) + (rgb[b + c].toInt() and 0xFF) * tx
                    val bottom = (rgb[d + c].toInt() and 0xFF) * (1 - tx) + (rgb[e + c].toInt() and 0xFF) * tx
                    out[(y * w + x) * 3 + c] = (top * (1 - ty) + bottom * ty).roundToInt().toByte()
                }
            }
        }
        return PixelImage(w, h, out)
    }

    private const val MAX_PIXELS = 6_000_000L
    private const val GLARE_VALUE = 232
    private const val HALO_FLOOR = 150
    private const val EXCESS_FROM = 18f
    private const val EXCESS_TO = 55f
    private const val LUMA_R = 77
    private const val LUMA_G = 150
    private const val LUMA_B = 29
    private const val LUMA_SHIFT = 8
    private const val SATURATION_NUM = 18
    private const val SATURATION_DEN = 100
    private const val GROW_DIVISOR = 160
    private const val SHAPE_TOLERANCE = 0.12f
    private const val COARSE_EDGE = 160
    private const val MIN_SEARCH = 4
    private const val SEARCH_SHARE = 0.18f
    private const val FINE_STEP = 3
    private const val SPREAD = 40.0
    private const val MAX_COST = 38.0
    private const val VALLEY = 0.7
    private const val MIN_VALID_SHARE = 0.25f
    private const val GAIN_STEP = 4
    private const val MIN_GAIN_SAMPLES = 200
    private const val MIN_GAIN = 0.8f
    private const val MAX_GAIN = 1.25f
}
