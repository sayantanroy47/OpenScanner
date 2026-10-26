// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.engine.imaging.LumaImage
import kotlin.math.max

/**
 * A 64-bit fingerprint of what a frame looks like (M1 1.16-01), for telling "the same page again" from "the next page".
 *
 * A difference hash: the frame is shrunk to 9 x 8 by averaging, and each bit says whether a cell is brighter than the one to
 * its right. It ignores brightness and contrast changes (the whole picture moves together) and small shifts, and it changes
 * when the content does, which is exactly the question a stack of pages asks.
 */
object PerceptualHash {
    private const val COLUMNS = 9
    private const val ROWS = 8

    fun of(frame: LumaImage): Long {
        val cells = DoubleArray(COLUMNS * ROWS)
        for (row in 0 until ROWS) {
            val y0 = row * frame.height / ROWS
            val y1 = ((row + 1) * frame.height / ROWS).coerceAtLeast(y0 + 1)
            for (column in 0 until COLUMNS) {
                val x0 = column * frame.width / COLUMNS
                val x1 = ((column + 1) * frame.width / COLUMNS).coerceAtLeast(x0 + 1)
                var sum = 0L
                var count = 0
                for (y in y0 until y1.coerceAtMost(frame.height)) {
                    for (x in x0 until x1.coerceAtMost(frame.width)) {
                        sum += frame[x, y]
                        count++
                    }
                }
                cells[row * COLUMNS + column] = if (count == 0) 0.0 else sum.toDouble() / count
            }
        }
        var hash = 0L
        for (row in 0 until ROWS) {
            for (column in 0 until COLUMNS - 1) {
                hash = hash shl 1
                if (cells[row * COLUMNS + column] > cells[row * COLUMNS + column + 1]) hash = hash or 1L
            }
        }
        return hash
    }

    /** How many of the 64 bits differ. */
    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}

/**
 * Remembers the last few pages of a stack and says whether a new frame is one of them (M1 1.16-01).
 *
 * A page left under the phone, or put back by mistake, is photographed once. [window] is how many earlier pages count, and
 * [maxDistance] how many of 64 bits may differ for two frames to be called the same: a few, because a second photograph of
 * one page never matches bit for bit.
 */
class DuplicateGuard(
    private val window: Int = DEFAULT_WINDOW,
    private val maxDistance: Int = DEFAULT_DISTANCE,
) {
    // The analysis lane reads and remembers while the screen forgets (a deleted page): every access holds the guard's lock.
    private val recent = ArrayDeque<Long>()

    @Synchronized
    fun isDuplicate(hash: Long): Boolean = recent.any { PerceptualHash.distance(it, hash) <= maxDistance }

    /** Notes that a page with this fingerprint was kept. */
    @Synchronized
    fun remember(hash: Long) {
        recent.addLast(hash)
        while (recent.size > window) recent.removeFirst()
    }

    @Synchronized
    fun forget() = recent.clear()

    /** Forgets the most recent page, for when the person deletes it and wants to scan it again. */
    @Synchronized
    fun forgetLast() {
        if (recent.isNotEmpty()) recent.removeLast()
    }

    companion object {
        const val DEFAULT_WINDOW = 5
        const val DEFAULT_DISTANCE = 6
    }
}

/**
 * Decides when continuous mode takes the picture (M1 1.16-01).
 *
 * The camera's ordinary auto-capture fires after a fixed dwell of stable frames. Continuous mode is for stacks, where a
 * dwell per page is the slow part, and it asks a different question: *within the stable stretch, which frame is the
 * sharpest?* Once [minFrames] good frames have gone by, it keeps watching while sharpness is still climbing, and fires on
 * the first frame that is no sharper than the one before and within [tolerance] of the best seen - the top of the climb -
 * or at [maxFrames] whatever it has. A page held still gets its sharpest moment; a page that is only ever mediocre is not
 * waited on for ever.
 *
 * The scene-change half ("wait for the next page") is the guidance engine's `awaitingMoveAway`; this class starts again
 * from [reset] when a picture was taken.
 */
class ContinuousPolicy(
    private val minFrames: Int = DEFAULT_MIN_FRAMES,
    private val maxFrames: Int = DEFAULT_MAX_FRAMES,
    private val tolerance: Float = DEFAULT_TOLERANCE,
) {
    private var frames = 0
    private var best = 0f
    private var previous = 0f

    /** Feeds one frame. True when this is the frame to take. Locked, like [reset], because the screen may reset it mid-frame. */
    @Synchronized
    fun onFrame(good: Boolean, sharpness: Float): Boolean {
        if (!good) {
            reset()
            return false
        }
        frames++
        best = max(best, sharpness)
        val climbing = sharpness > previous * (1f + tolerance)
        previous = sharpness
        if (frames < minFrames) return false
        if (frames >= maxFrames) return true
        return !climbing && sharpness >= best * (1f - tolerance)
    }

    @Synchronized
    fun reset() {
        frames = 0
        best = 0f
        previous = 0f
    }

    companion object {
        const val DEFAULT_MIN_FRAMES = 3
        const val DEFAULT_MAX_FRAMES = 12
        const val DEFAULT_TOLERANCE = 0.05f
    }
}
