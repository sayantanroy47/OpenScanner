// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point

/**
 * Putting a person's corrected text back into a page's result (FR-OCR-006, M1 1.8-11).
 *
 * The text a person edits is the page's text in reading order - lines, with a blank line between blocks - which is
 * what [OcrText.of] produces. Reading it back has to keep the boxes wherever it can, because the boxes are what the
 * selection overlay and the PDF text layer hang on. When the edit left every line in its place (a typo fixed, a word
 * replaced) each line keeps its own box and its words are re-laid along it in proportion to their length. When lines
 * were added, removed or joined, the edited lines are matched to the page's own by their words (the longest run of lines
 * that agree, in order): a line that still reads mostly as one on the page keeps that line's box, and only a line that
 * matches nothing - one the person typed, or one they rewrote beyond recognition - is left without one. Search finds every
 * word either way; the overlay draws the ones it can place.
 */
object OcrEdit {
    /** [original] with its text replaced by [edited]; the result is marked as a person's own. */
    fun apply(original: OcrPageResult, edited: String): OcrPageResult {
        val blocks = edited.replace("\r\n", "\n").trim().split(Regex("\n{2,}")).filter { it.isNotBlank() }
        val newLines = blocks.flatMapIndexed { block, text ->
            text.lines().filter { it.isNotBlank() }.map { block to it }
        }
        val sameShape = newLines.size == original.lines.size
        val matched = if (sameShape) null else matchLines(original.lines.map { it.text }, newLines.map { it.second })
        val lines = newLines.mapIndexed { index, (block, text) ->
            val source = if (sameShape) index else matched?.get(index)
            val box = source?.let { original.lines.getOrNull(it)?.bounds }
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            OcrLine(layOut(words, box, index, block, original.lines.getOrNull(index)?.words?.firstOrNull()), block)
        }
        return original.copy(lines = lines, userEdited = true)
    }

    /**
     * [original] with one word's text replaced (M1 1.21-02): the word keeps its place and its box and becomes one a person is
     * sure of (confidence 1, no alternatives), and the page is marked as a person's own so a later pass does not undo it.
     * A replacement with spaces in it splits the word (a missed space): the words share the old word's box in proportion to
     * their length. A reference to no word, or an empty replacement, changes nothing.
     */
    fun replaceWord(original: OcrPageResult, ref: OcrSelection.WordRef, text: String): OcrPageResult {
        val pieces = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return original
        val line = original.lines.getOrNull(ref.line) ?: return original
        val word = line.words.getOrNull(ref.word) ?: return original
        val fixed = if (pieces.size == 1) {
            listOf(word.copy(text = pieces.single(), confidence = 1f, alternatives = emptyList()))
        } else {
            layOut(pieces, word.bounds.takeIf { word.hasUsableBox }, word.lineIndex, word.blockIndex, word)
        }
        return withLine(original, ref.line) { words ->
            words.subList(0, ref.word) + fixed + words.subList(ref.word + 1, words.size)
        }
    }

    /**
     * [original] with the word at [ref] and the one after it on its line made one word (an invented space): its text is the
     * two run together and its box covers both. A word that is the last on its line has nothing to join, and nothing changes.
     */
    fun joinWithNext(original: OcrPageResult, ref: OcrSelection.WordRef): OcrPageResult {
        val line = original.lines.getOrNull(ref.line) ?: return original
        val first = line.words.getOrNull(ref.word) ?: return original
        val second = line.words.getOrNull(ref.word + 1) ?: return original
        val corners = if (first.hasUsableBox && second.hasUsableBox) {
            val a = first.bounds
            val b = second.bounds
            val left = minOf(a[0], b[0])
            val top = minOf(a[1], b[1])
            val right = maxOf(a[2], b[2])
            val bottom = maxOf(a[3], b[3])
            listOf(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom))
        } else {
            emptyList()
        }
        val joined = first.copy(
            text = first.text + second.text,
            corners = corners,
            confidence = 1f,
            alternatives = emptyList(),
        )
        return withLine(original, ref.line) { words ->
            words.subList(0, ref.word) + joined + words.subList(ref.word + 2, words.size)
        }
    }

    private fun withLine(original: OcrPageResult, index: Int, change: (List<OcrWord>) -> List<OcrWord>): OcrPageResult {
        val lines = original.lines.mapIndexed { l, current ->
            if (l ==
                index
            )
                current.copy(words = change(current.words))
            else
                current
        }
        return original.copy(lines = lines, userEdited = true)
    }

    /**
     * For each edited line, the page line it still is, or null (M1 1.8-11): an alignment that keeps the order of both, scoring a
     * pair by the share of words they have in common, and pairing only lines that share at least half of their words.
     */
    internal fun matchLines(page: List<String>, edited: List<String>): Map<Int, Int> {
        fun words(text: String) = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val a = page.map(::words)
        val b = edited.map(::words)
        fun score(i: Int, j: Int): Double {
            if (a[i].isEmpty() || b[j].isEmpty()) return 0.0
            val common = a[i].toMutableList().let { pool -> b[j].count { pool.remove(it) } }
            val share = common.toDouble() / maxOf(a[i].size, b[j].size)
            return if (share >= MIN_LINE_MATCH) share else 0.0
        }
        val best = Array(a.size + 1) { DoubleArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                val pair = score(i, j).let { if (it > 0) it + best[i + 1][j + 1] else 0.0 }
                best[i][j] = maxOf(pair, best[i + 1][j], best[i][j + 1])
            }
        }
        val out = HashMap<Int, Int>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            val s = score(i, j)
            when {
                s > 0 && best[i][j] == s + best[i + 1][j + 1] -> {
                    out[j] = i
                    i++
                    j++
                }

                best[i][j] == best[i + 1][j] -> {
                    i++
                }

                else -> {
                    j++
                }
            }
        }
        return out
    }

    private const val MIN_LINE_MATCH = 0.5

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
