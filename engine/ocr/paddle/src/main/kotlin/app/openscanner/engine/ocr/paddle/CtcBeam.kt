// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

/**
 * The likeliest few readings of a stretch of a line, by CTC prefix beam search (M1 1.21-02).
 *
 * Greedy decoding keeps one character per step. A word read wrongly in two places is then offered no single fix, because each
 * swap alone is still wrong. The beam keeps [width] partial readings at every step, each with the probability of having got
 * there ending on a blank and ending on its last character (the two must be kept apart: "ll" needs a blank between the two
 * l's, "l" repeated over two steps does not), so readings that differ in several places compete on their whole probability.
 *
 * It runs on what the decoder kept of the model's output: the [StepTops] few likeliest classes of each step, which is where
 * every reading worth offering lives. A reading with a space in it is not a word and is left out.
 */
internal object CtcBeam {
    /** The few likeliest classes of each time step: `classes[t]` and `probabilities[t]`, likeliest first. */
    class StepTops(val classes: Array<IntArray>, val probabilities: Array<FloatArray>) {
        val steps: Int get() = classes.size
    }

    private class Beam(var blank: Double, var last: Double) {
        val total: Double get() = blank + last
    }

    /**
     * The best [count] readings of steps [from]..[to] (inclusive), likeliest first, with their share of the probability of the
     * readings found. [textOf] names a class; null is the blank (or a class with no text).
     */
    fun search(
        tops: StepTops,
        from: Int,
        to: Int,
        textOf: (Int) -> String?,
        width: Int = DEFAULT_WIDTH,
        count: Int = DEFAULT_COUNT,
    ): List<Pair<String, Float>> {
        if (from < 0 || to >= tops.steps || from > to) return emptyList()
        // A prefix is a list of classes; the key joins them so equal prefixes merge.
        var beams = LinkedHashMap<List<Int>, Beam>().apply { put(emptyList(), Beam(1.0, 0.0)) }
        for (t in from..to) {
            val next = LinkedHashMap<List<Int>, Beam>()
            fun at(prefix: List<Int>) = next.getOrPut(prefix) { Beam(0.0, 0.0) }
            for ((prefix, beam) in beams) {
                val classes = tops.classes[t]
                val probabilities = tops.probabilities[t]
                for (i in classes.indices) {
                    val c = classes[i]
                    val p = probabilities[i].toDouble()
                    if (textOf(c) == null) {
                        // A blank: the prefix stays, now ending on a blank.
                        at(prefix).blank += beam.total * p
                        continue
                    }
                    val end = prefix.lastOrNull()
                    val extended = prefix + c
                    // Same character, not same class: two classes that write one character merge like one.
                    if (end != null && textOf(end) == textOf(c)) {
                        // The same character again: without a blank between, it is the same character held longer...
                        at(prefix).last += beam.last * p
                        // ...and after a blank it is a second one.
                        at(extended).last += beam.blank * p
                    } else {
                        at(extended).last += beam.total * p
                    }
                }
            }
            // A prefix that was only touched with a probability of zero (a repeat with no blank before it) is not a reading.
            beams = next.entries.filter { it.value.total > 0.0 }.sortedByDescending { it.value.total }.take(width)
                .associateTo(LinkedHashMap()) { it.key to it.value }
        }
        val readings = beams.entries
            .map { (prefix, beam) -> prefix.joinToString("") { textOf(it).orEmpty() } to beam.total }
            .filter { (text, _) -> text.isNotEmpty() && ' ' !in text }
            .groupBy({ it.first }, { it.second })
            .map { (text, ps) -> text to ps.sum() }
            .sortedByDescending { it.second }
        val total = readings.sumOf { it.second }.takeIf { it > 0 } ?: return emptyList()
        return readings.take(count).map { (text, p) -> text to (p / total).toFloat() }
    }

    const val DEFAULT_WIDTH = 8
    const val DEFAULT_COUNT = 4

    /** How many classes of each step are kept for the search. */
    const val KEEP_PER_STEP = 5
}
