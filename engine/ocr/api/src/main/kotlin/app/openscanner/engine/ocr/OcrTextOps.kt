// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point

/**
 * Putting a person's corrected text back into a page's result (FR-OCR-006, M1 1.8-11).
 *
 * The text a person edits is the page's text in reading order - lines, with a blank line between blocks - which is
 * what [OcrText.of] produces. Reading it back has to keep the boxes wherever it can, because the boxes are what the
 * selection overlay and the PDF text layer hang on. When the edit left every line in its place (a typo fixed, a word
 * replaced) each line keeps its own box and its words are re-laid along it in proportion to their length. When the
 * number of lines changed, the lines no longer line up with anything on the page, so the edit keeps the *text* and the
 * words have no usable box: search finds them, the text view shows them, and the overlay simply has nothing to draw.
 */
object OcrEdit {
    /** [original] with its text replaced by [edited]; the result is marked as a person's own. */
    fun apply(original: OcrPageResult, edited: String): OcrPageResult {
        val blocks = edited.replace("\r\n", "\n").trim().split(Regex("\n{2,}")).filter { it.isNotBlank() }
        val newLines = blocks.flatMapIndexed { block, text ->
            text.lines().filter { it.isNotBlank() }.map { block to it }
        }
        val sameShape = newLines.size == original.lines.size
        val lines = newLines.mapIndexed { index, (block, text) ->
            val box = if (sameShape) original.lines[index].bounds else null
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            OcrLine(layOut(words, box, index, block, original.lines.getOrNull(index)?.words?.firstOrNull()), block)
        }
        return original.copy(lines = lines, userEdited = true)
    }

    /**
     * [original] with one word's text replaced (M1 1.21-02): the word keeps its place and its box and becomes one a person is
     * sure of (confidence 1, no alternatives), and the page is marked as a person's own so a later pass does not undo it.
     * A reference to no word, or an empty replacement, changes nothing.
     */
    fun replaceWord(original: OcrPageResult, ref: OcrSelection.WordRef, text: String): OcrPageResult {
        val replacement = text.trim()
        if (replacement.isEmpty() || replacement.any { it.isWhitespace() }) return original
        val line = original.lines.getOrNull(ref.line) ?: return original
        val word = line.words.getOrNull(ref.word) ?: return original
        val fixed = word.copy(text = replacement, confidence = 1f, alternatives = emptyList())
        val lines = original.lines.mapIndexed { l, current ->
            if (l != ref.line) {
                current
            } else {
                current.copy(
                    words = current.words.mapIndexed { w, candidate ->
                        if (w ==
                            ref.word
                        )
                            fixed
                        else
                            candidate
                    },
                )
            }
        }
        return original.copy(lines = lines, userEdited = true)
    }

    /** Lays [words] along [box] (left, top, right, bottom) in proportion to their lengths; no box, no usable corners. */
    private fun layOut(words: List<String>, box: FloatArray?, line: Int, block: Int, like: OcrWord?): List<OcrWord> {
        // The line's width is the words and the spaces between them, so the last word ends where the line ends.
        val total = (words.sumOf { it.length } + (words.size - 1)).coerceAtLeast(1)
        var used = 0
        return words.map { word ->
            val corners = if (box == null) {
                emptyList()
            } else {
                val width = box[2] - box[0]
                val x0 = box[0] + width * used / total
                val x1 = box[0] + width * (used + word.length) / total
                listOf(Point(x0, box[1]), Point(x1, box[1]), Point(x1, box[3]), Point(x0, box[3]))
            }
            used += word.length + 1
            // A corrected word is one a person is sure of.
            OcrWord(word, corners, confidence = like?.let { 1f } ?: 1f, lineIndex = line, blockIndex = block)
        }
    }
}

/**
 * Choosing text on the page by touch (FR-OCR-005, M1 1.8-10).
 *
 * A long press selects the **word** under the finger; pressing again at the same place widens it to the **line**, then
 * the **block**, then the **whole page** - the ladder every text selection on a phone climbs, here driven by the OCR
 * result's own structure instead of by glyphs. The functions are pure: a point in page fractions and a result in, a
 * selection out, so the whole behaviour is testable without a screen.
 */
object OcrSelection {
    /** What is selected: the words, as `(lineIndex, wordIndex)` pairs into [OcrPageResult.lines]. */
    data class Selection(val level: Level, val words: List<WordRef>)

    data class WordRef(val line: Int, val word: Int)

    /** [RANGE] is a stretch set by dragging a handle; pressing inside it again widens it to the line, as from a word. */
    enum class Level { WORD, LINE, BLOCK, PAGE, RANGE }

    /** Which end of a selection a handle moves. */
    enum class End { START, END }

    /** The word at ([x], [y]) in page fractions, allowing [slop] of the page's size around its box, or null. */
    fun wordAt(result: OcrPageResult, x: Float, y: Float, slop: Float = DEFAULT_SLOP): WordRef? {
        var best: WordRef? = null
        var bestDistance = Float.MAX_VALUE
        result.lines.forEachIndexed { lineIndex, line ->
            line.words.forEachIndexed { wordIndex, word ->
                if (!word.hasUsableBox) return@forEachIndexed
                val box = word.bounds
                val dx = maxOf(box[0] - x, 0f, x - box[2])
                val dy = maxOf(box[1] - y, 0f, y - box[3])
                val distance = dx * dx + dy * dy
                if (dx <= slop && dy <= slop && distance < bestDistance) {
                    bestDistance = distance
                    best = WordRef(lineIndex, wordIndex)
                }
            }
        }
        return best
    }

    /** The selection a long press at ([x], [y]) makes, given what is selected [now]; null when nothing is under it. */
    fun press(result: OcrPageResult, now: Selection?, x: Float, y: Float): Selection? {
        val hit = wordAt(result, x, y) ?: return null
        val sameSpot = now != null && hit in now.words
        val level = if (!sameSpot || now == null) Level.WORD else next(now.level)
        return select(result, hit, level)
    }

    /** The selection of [level] around [anchor]. */
    fun select(result: OcrPageResult, anchor: WordRef, level: Level): Selection {
        val words = when (level) {
            // A range around one word is that word; a range is made by dragging, not by asking for one.
            Level.WORD, Level.RANGE -> {
                listOf(anchor)
            }

            Level.LINE -> {
                refsOf(result) { line, _ -> line == anchor.line }
            }

            Level.BLOCK -> {
                val block = result.lines[anchor.line].blockIndex
                refsOf(result) { line, _ -> result.lines[line].blockIndex == block }
            }

            Level.PAGE -> {
                refsOf(result) { _, _ -> true }
            }
        }
        return Selection(level, words)
    }

    /** The whole page, which "Select all" and "Copy all" use. */
    fun all(result: OcrPageResult): Selection =
        Selection(Level.PAGE, refsOf(result) { _, _ -> true })

    /** The text of [selection]: words joined by spaces, lines by a line break, blocks by a blank line. */
    fun textOf(result: OcrPageResult, selection: Selection): String {
        val byLine = selection.words.groupBy { it.line }.toSortedMap()
        val out = StringBuilder()
        var previousBlock: Int? = null
        for ((line, refs) in byLine) {
            val block = result.lines[line].blockIndex
            if (previousBlock != null) out.append(if (block != previousBlock) "\n\n" else "\n")
            out.append(refs.sortedBy { it.word }.joinToString(" ") { result.lines[line].words[it.word].text })
            previousBlock = block
        }
        return out.toString()
    }

    /**
     * The selection with its [end] moved to the word nearest ([x], [y]) (M1 1.8-10): every word between the two ends in reading
     * order. A handle dragged past the other end swaps them, so the selection never turns inside out. Null [now] stays null.
     */
    fun drag(result: OcrPageResult, now: Selection?, end: End, x: Float, y: Float): Selection? {
        if (now == null || now.words.isEmpty()) return now
        val order = refsOf(result) { _, _ -> true }
        val target = wordAt(result, x, y, HANDLE_SLOP) ?: return now
        val first = order.indexOf(now.words.minWith(READING))
        val last = order.indexOf(now.words.maxWith(READING))
        val moved = order.indexOf(target)
        if (first < 0 || last < 0 || moved < 0) return now
        val (from, to) = if (end == End.START) moved to last else first to moved
        val range = order.subList(minOf(from, to), maxOf(from, to) + 1)
        return Selection(Level.RANGE, range)
    }

    /** Reading order: lines in order, words within a line in order. */
    private val READING = compareBy<WordRef>({ it.line }, { it.word })

    /** A handle is let go a little away from the text; the nearest word within this share of the page counts. */
    private const val HANDLE_SLOP = 0.06f

    private fun next(level: Level) = when (level) {
        Level.RANGE -> Level.LINE
        Level.WORD -> Level.LINE
        Level.LINE -> Level.BLOCK
        Level.BLOCK, Level.PAGE -> Level.PAGE
    }

    private fun refsOf(result: OcrPageResult, keep: (line: Int, word: Int) -> Boolean): List<WordRef> =
        result.lines.flatMapIndexed { line, l ->
            l.words.indices.filter { keep(line, it) }.map { WordRef(line, it) }
        }

    /** How far outside a word's box, as a fraction of the page, a touch still counts as on it. */
    const val DEFAULT_SLOP = 0.012f
}
