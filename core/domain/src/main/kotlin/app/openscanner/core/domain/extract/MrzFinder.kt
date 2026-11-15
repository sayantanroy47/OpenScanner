// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult

/**
 * Finds the machine-readable zone in what OCR read from a page, and reads it (M1 1.14-03, FR-CAP-020).
 *
 * ## Two steps, and why the second is not "recognition constrained to `A-Z0-9<`"
 *
 * The plan asks for recognition limited to the zone's alphabet. The OCR engine exposes no character whitelist, so the
 * constraint is applied **to its answer**: each character is read as the class of character its position can hold. A
 * check digit cannot be `O`, so an `O` there is a `0`; a country code cannot hold a `5`, so a `5` there is an `S`. That
 * recovers the confusions OCR-B text actually produces (`O`/`0`, `I`/`1`, `S`/`5`, `B`/`8`, `Z`/`2`, `G`/`6`), and the
 * check digits then say whether the result is right, so a wrong correction is flagged and not trusted. What it cannot
 * recover is a line the engine dropped or split in two; a dedicated OCR-B model is the answer to that, and it is recorded
 * as not built.
 *
 * ## Which lines
 *
 * A zone is two or three **consecutive** lines of the same, fixed width ([MrzFormat]), made of capitals, digits and
 * `<`, with a high density of the filler. Anything else on a passport's data page is words, so the test is cheap and
 * strict: a line must be almost entirely in the alphabet (after common look-alikes for `<` are folded), and long enough.
 */
object MrzFinder {
    private const val MIN_LENGTH = 26
    private const val MIN_ALPHABET_SHARE = 0.85f
    private const val WIDTH_TOLERANCE = 3
    private const val FILLER_RUN = 4

    /** `<` as OCR writes it: guillemets, angle brackets, the fullwidth sign. */
    private val FILLERS = setOf('«', '‹', '〈', '＜', '〈', '<', '˂')

    /** The best-reading zone on the page, or null. A zone with every check wrong is not returned: it is probably not one. */
    fun find(page: OcrPageResult): MrzData? = find(page.lines)

    fun find(lines: List<OcrLine>): MrzData? {
        // A line with no usable box has no top to sort by, so it keeps the top of the line before it (the page is in reading order):
        // taken as 0 it would sort to the top of the page and put the zone's lines out of order.
        var top = 0f
        val candidates = lines
            .map { line ->
                if (line.words.any { it.hasUsableBox }) top = line.bounds?.get(1) ?: top
                top to line
            }
            .sortedBy { (lineTop, _) -> lineTop }
            .mapNotNull { (_, line) -> clean(line.text) }
        var best: MrzData? = null
        var bestScore = 0
        for (format in MrzFormat.entries) {
            for (start in 0..candidates.size - format.lines) {
                val window = candidates.subList(start, start + format.lines)
                val fitted = window.map { fit(it, format.width) ?: return@map null }
                if (fitted.any { it == null }) continue
                val parsed = MrzParser.parse(correct(fitted.filterNotNull(), format)) ?: continue
                val score = parsed.checks.count { it.valid }
                if (score > bestScore) {
                    best = parsed
                    bestScore = score
                }
            }
        }
        return best
    }

    /** A line folded into the zone's alphabet, or null when it is not close enough to be a zone line. */
    internal fun clean(text: String): String? {
        val folded = StringBuilder()
        var inAlphabet = 0
        var total = 0
        for (c in text) {
            if (c.isWhitespace()) continue
            total++
            val upper = c.uppercaseChar()
            when {
                c in FILLERS -> {
                    folded.append('<')
                    inAlphabet++
                }

                (upper in 'A'..'Z' && upper.code < 128) || upper in '0'..'9' -> {
                    folded.append(upper)
                    inAlphabet++
                }
            }
        }
        if (total < MIN_LENGTH || inAlphabet.toFloat() / total < MIN_ALPHABET_SHARE) return null
        return folded.toString()
    }

    /** [line] at exactly [width] characters: a short line is padded with filler, a long one is cut, a far-off one is not. */
    private fun fit(line: String, width: Int): String? = when {
        line.length < width - WIDTH_TOLERANCE || line.length > width + WIDTH_TOLERANCE -> null
        line.length < width -> line.padEnd(width, '<')
        else -> line.take(width)
    }

    /** Reads each position as the class of character it can hold. */
    internal fun correct(lines: List<String>, format: MrzFormat): List<String> {
        val classes = when (format) {
            MrzFormat.TD3 -> listOf(
                "AAAAA" + "A".repeat(39),
                "NNNNNNNNN" + "D" + "AAA" + "DDDDDD" + "D" + "A" + "DDDDDD" + "D" + "N".repeat(14) + "D" + "D",
            )

            MrzFormat.TD2 -> listOf(
                "AAAAA" + "A".repeat(31),
                "NNNNNNNNN" + "D" + "AAA" + "DDDDDD" + "D" + "A" + "DDDDDD" + "D" + "N".repeat(7) + "D",
            )

            MrzFormat.TD1 -> listOf(
                "AAAAA" + "N".repeat(9) + "D" + "N".repeat(15),
                "DDDDDD" + "D" + "A" + "DDDDDD" + "D" + "AAA" + "N".repeat(11) + "D",
                "A".repeat(30),
            )
        }
        return lines.mapIndexed { i, line -> apply(line, classes[i], nameZone = i == nameLine(format)) }
    }

    private fun nameLine(format: MrzFormat): Int = if (format == MrzFormat.TD1) 2 else 0

    private fun apply(line: String, classes: String, nameZone: Boolean): String {
        val out = StringBuilder(line.length)
        for (i in line.indices) {
            val c = line[i]
            out.append(
                when (classes[i]) {
                    'D' -> toDigit(c)
                    'A' -> toLetter(c)
                    else -> c
                },
            )
        }
        // OCR reads a long run of filler as K, C, E or L; a name does not end in four of the same letter.
        val text = out.toString()
        return if (nameZone) foldFillerRun(text) else text
    }

    private fun foldFillerRun(text: String): String {
        val last = text.last()
        if (last !in "KCEL") return text
        val run = text.takeLastWhile { it == last }.length
        return if (run >= FILLER_RUN) text.dropLast(run) + "<".repeat(run) else text
    }

    private fun toDigit(c: Char): Char = when (c) {
        'O', 'Q', 'D' -> '0'
        'I', 'L' -> '1'
        'Z' -> '2'
        'S' -> '5'
        'G' -> '6'
        'T' -> '7'
        'B' -> '8'
        else -> c
    }

    private fun toLetter(c: Char): Char = when (c) {
        '0' -> 'O'
        '1' -> 'I'
        '2' -> 'Z'
        '5' -> 'S'
        '6' -> 'G'
        '8' -> 'B'
        else -> c
    }
}
