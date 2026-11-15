// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import kotlin.math.max
import kotlin.math.min

/**
 * Where a word starts and ends along its line (round 4, DT7-C1).
 *
 * The recogniser says at which of its output steps it read a letter, and that is somewhere inside the letter, not at its edge.
 * Measured on drawn lines (`WordBoxCoverageTest`), a word's first step sat up to two and a half steps inside its first letter and
 * its last step up to three and a half steps before the end of its last letter (a wide letter, W or M, is read near its start or
 * its middle). A box made from those steps alone left part of the first digit of a card number outside the black bar of a masked
 * copy.
 *
 * So the edges are found from the line's own pixels ([along]): from the steps a word was read at, outwards to the first blank
 * columns, which is where the word's ink ends. Two words share the space between them, each taking at most one step of it. Where the
 * pixels do not show a space (an underlined line, a line with no paper between its words), the steps alone decide ([of]).
 *
 * A step is eight pixels of a strip 48 tall, a sixth of the line's height.
 */
internal object WordSpan {
    /** The most a word reaches before its first step when only the steps are known. */
    const val REACH_BEFORE: Float = 3f

    /** The most a word reaches after its last step when only the steps are known: the widest letter is about five and a half steps. */
    const val REACH_AFTER: Float = 5f

    /** What the word on the right takes of the space before it, when the space is wide enough to give the rest to the left. */
    const val BEFORE_NEXT: Float = 2f

    /** Blank columns in a row that end a word's ink: the gap between two letters of a word is narrower. */
    private const val MIN_QUIET = 3

    /** How far from its steps, in steps, a word's ink is looked for. */
    private const val SCAN_STEPS = 6f

    /** A strip whose loudest and quietest columns differ by less than this has no writing to find the edges of. */
    private const val MIN_CONTRAST = 0.04f

    /** A column is blank when its ink is within this share of the way from the strip's quietest columns to its loudest. */
    private const val QUIET_SHARE = 0.15f

    /**
     * The start and the end of each word as fractions of the line's length (0 at the start of the line's box, 1 at its end; a word
     * at the end of the line may pass it a little). [words] are the steps each word was read at, in reading order, on a line of
     * [steps] steps. [ink] is the line's column ink ([ColumnInk]) and [stepPx] a step's width on it; with no ink the steps decide.
     */
    fun along(words: List<IntRange>, steps: Int, ink: FloatArray?, stepPx: Float): List<Pair<Float, Float>> {
        if (words.isEmpty()) return emptyList()
        val count = steps.coerceAtLeast(1)
        val bySteps = words.indices.map { i ->
            of(words[i].first, words[i].last, words.getOrNull(i - 1)?.last, words.getOrNull(i + 1)?.first, count)
        }
        val quiet = if (ink == null || ink.isEmpty() || stepPx <= 0f) null else quietColumns(ink)
        if (quiet == null) return bySteps.map { (from, to) -> from / count to to / count }

        val width = quiet.size.toFloat()
        val reach = SCAN_STEPS * stepPx
        val starts = FloatArray(words.size) { (words[it].first * stepPx).coerceIn(0f, width) }
        val ends = FloatArray(words.size) { ((words[it].last + 1) * stepPx).coerceIn(0f, width) }
        // Where each word's ink ends, then where it starts: a word's start is not looked for past the end of the word before it.
        val inkEnd = arrayOfNulls<Float>(words.size)
        val inkStart = arrayOfNulls<Float>(words.size)
        for (i in words.indices) {
            val limit = if (i < words.lastIndex) starts[i + 1] else width
            inkEnd[i] = endOfInk(quiet, ends[i], min(limit, ends[i] + reach))
        }
        for (i in words.indices) {
            val limit = if (i > 0) inkEnd[i - 1] ?: ends[i - 1] else 0f
            inkStart[i] = startOfInk(quiet, starts[i], max(limit, starts[i] - reach))
        }

        val from = FloatArray(words.size)
        val to = FloatArray(words.size)
        // The ends of the line: a step past the ink, or what the steps say when the ink's end was not found.
        from[0] = inkStart[0]?.let { it - stepPx } ?: (bySteps[0].first * stepPx)
        to[words.lastIndex] = inkEnd[words.lastIndex]?.let { it + stepPx } ?: (bySteps[words.lastIndex].second * stepPx)
        for (i in 0 until words.lastIndex) {
            val left = inkEnd[i]
            val right = inkStart[i + 1]
            if (left != null && right != null && right >= left) {
                // The space between them is shared, and neither takes more than a step of it.
                val share = min((right - left) / 2f, stepPx)
                to[i] = left + share
                from[i + 1] = right - share
            } else {
                to[i] = bySteps[i].second * stepPx
                from[i + 1] = bySteps[i + 1].first * stepPx
            }
        }
        return words.indices.map { i ->
            // Never less than the steps the word was read at.
            val start = min(from[i], starts[i])
            val end = max(to[i], ends[i])
            start / width to end / width
        }
    }

    /**
     * The start and the end of a word read at steps [first]..[last] on a line of [steps] steps, as steps (fractions allowed), from
     * the steps alone. [previousLast] is the last step of the word before it and [nextFirst] the first step of the word after it;
     * null at the ends of the line.
     *
     * Between two words the space is shared: the word on the right takes at most [BEFORE_NEXT] steps of it and the word on the left
     * the rest, never less than half and never more than [REACH_AFTER]. Two columns that share a line do not grow across the space
     * between them, and the first and the last word of a line take their whole reach.
     */
    fun of(first: Int, last: Int, previousLast: Int?, nextFirst: Int?, steps: Int): Pair<Float, Float> {
        val start = first.toFloat()
        val end = last + 1f
        val before = if (previousLast == null) {
            REACH_BEFORE
        } else {
            val gap = (start - (previousLast + 1f)).coerceAtLeast(0f)
            (gap - takenAfter(gap)).coerceIn(0f, REACH_BEFORE)
        }
        val after = if (nextFirst == null) REACH_AFTER else takenAfter((nextFirst - end).coerceAtLeast(0f))
        val from = (start - before).coerceAtLeast(-REACH_BEFORE)
        val to = (end + after).coerceAtMost(steps + REACH_AFTER)
        return from to to.coerceAtLeast(from)
    }

    /** What the word on the left takes of a space of [gap] steps between two words. */
    private fun takenAfter(gap: Float): Float = maxOf(gap / 2f, gap - BEFORE_NEXT).coerceAtMost(REACH_AFTER)

    /**
     * Which columns are blank, or null when the strip has too little contrast to say. The quietest columns are the paper and the
     * loudest the letters' stems; a column is blank when it is close to the paper.
     */
    internal fun quietColumns(ink: FloatArray): BooleanArray? {
        val sorted = ink.sortedArray()
        val paper = sorted[(sorted.size * 0.02f).toInt().coerceIn(0, sorted.lastIndex)]
        val letters = sorted[(sorted.size * 0.95f).toInt().coerceIn(0, sorted.lastIndex)]
        if (letters - paper < MIN_CONTRAST) return null
        val threshold = paper + QUIET_SHARE * (letters - paper)
        return BooleanArray(ink.size) { ink[it] <= threshold }
    }

    /**
     * The column where the ink that reaches [from] ends, going right: the first of [MIN_QUIET] blank columns in a row. The end of
     * the strip ends the ink too. Null when the ink goes on to [limit] and [limit] is not the strip's end.
     */
    private fun endOfInk(quiet: BooleanArray, from: Float, limit: Float): Float? {
        val last = min(limit.toInt(), quiet.size)
        var run = 0
        var x = from.toInt().coerceIn(0, quiet.size)
        while (x < last) {
            if (quiet[x]) {
                run++
                if (run >= MIN_QUIET) return (x - run + 1).toFloat()
            } else {
                run = 0
            }
            x++
        }
        return if (last >= quiet.size) (quiet.size - run).toFloat() else null
    }

    /** The column where the ink that reaches [from] starts, going left; the mirror of [endOfInk]. */
    private fun startOfInk(quiet: BooleanArray, from: Float, limit: Float): Float? {
        val first = max(limit.toInt(), 0)
        var run = 0
        var x = from.toInt().coerceIn(0, quiet.size) - 1
        while (x >= first) {
            if (quiet[x]) {
                run++
                if (run >= MIN_QUIET) return (x + run).toFloat()
            } else {
                run = 0
            }
            x--
        }
        return if (first <= 0) run.toFloat() else null
    }
}
