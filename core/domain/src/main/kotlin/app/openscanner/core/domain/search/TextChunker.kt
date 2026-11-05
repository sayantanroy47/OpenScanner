// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

/**
 * Cuts a page's recognised text into passages a question can be matched to (M6 6.4).
 *
 * A whole page is too coarse to answer a question about one line of it, and a line is too little context to read. A chunk
 * is a few sentences: long enough to read on its own, short enough that its vector means one thing.
 *
 * The cut follows the text's own structure first: paragraphs, then sentences, then words. A unit is never split across two
 * chunks unless it is longer than a whole chunk on its own, which only a word run without punctuation can be. Consecutive
 * chunks share their last few units ([overlap] characters), so a fact that sits on a boundary is in both.
 */
object TextChunker {
    /** A chunk's length in characters, as close as the text's own breaks allow. */
    const val TARGET_CHARS: Int = 700

    /** How much of the previous chunk's end the next one starts with. */
    const val OVERLAP_CHARS: Int = 120

    /**
     * The chunks of [text], in reading order. Blank text gives none.
     *
     * @throws IllegalArgumentException when [target] is not positive or [overlap] is not less than it.
     */
    fun chunk(text: String, target: Int = TARGET_CHARS, overlap: Int = OVERLAP_CHARS): List<String> {
        require(target > 0) { "target must be positive" }
        require(overlap in 0 until target) { "overlap must be smaller than the target" }
        val units = units(text, target)
        val chunks = mutableListOf<String>()
        var current: List<String> = emptyList()
        for (unit in units) {
            if (current.isNotEmpty() && joinedLength(current + unit) > target) {
                chunks += current.joinToString(" ")
                current = tail(current, overlap)
                // The carried tail must leave room for the next unit, or the chunk would be the tail alone and the
                // loop would make no progress.
                if (joinedLength(current + unit) > target) current = emptyList()
            }
            current = current + unit
        }
        if (current.isNotEmpty()) chunks += current.joinToString(" ")
        return chunks
    }

    /** The text as the smallest pieces the packing needs: sentences, and words for a sentence longer than a chunk. */
    internal fun units(text: String, target: Int): List<String> {
        val units = mutableListOf<String>()
        text.replace("\r", "")
            .split(PARAGRAPH_BREAK)
            .map { collapse(it) }
            .filter { it.isNotEmpty() }
            .forEach { paragraph ->
                paragraph.split(SENTENCE_BREAK)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { sentence ->
                        if (sentence.length <= target) units += sentence else units += splitWords(sentence, target)
                    }
            }
        return units
    }

    /**
     * Greedy word packing for one sentence longer than a chunk. A word longer than a whole chunk (a run of Han or kana with no
     * spaces, a long number) is cut into pieces of the target length, so no chunk is longer than the target.
     */
    private fun splitWords(sentence: String, target: Int): List<String> {
        val pieces = mutableListOf<String>()
        var piece = StringBuilder()
        for (word in sentence.split(' ').filter { it.isNotEmpty() }) {
            if (word.length > target) {
                if (piece.isNotEmpty()) {
                    pieces += piece.toString()
                    piece = StringBuilder()
                }
                pieces += sliceWord(word, target)
                continue
            }
            if (piece.isNotEmpty() && piece.length + 1 + word.length > target) {
                pieces += piece.toString()
                piece = StringBuilder()
            }
            if (piece.isNotEmpty()) piece.append(' ')
            piece.append(word)
        }
        if (piece.isNotEmpty()) pieces += piece.toString()
        return pieces
    }

    /** [word] cut into pieces of at most [target] characters, never between the two halves of a surrogate pair. */
    private fun sliceWord(word: String, target: Int): List<String> {
        val slices = mutableListOf<String>()
        var start = 0
        while (start < word.length) {
            var end = minOf(start + target, word.length)
            if (end < word.length && Character.isHighSurrogate(word[end - 1])) end--
            if (end <= start) end = minOf(start + 2, word.length)
            slices += word.substring(start, end)
            start = end
        }
        return slices
    }

    private fun collapse(text: String): String = text.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

    private fun joinedLength(units: List<String>): Int = units.sumOf { it.length } + (units.size - 1).coerceAtLeast(0)

    /** The last units of [units] whose joined length fits in [limit]. */
    private fun tail(units: List<String>, limit: Int): List<String> {
        val kept = ArrayDeque<String>()
        for (unit in units.asReversed()) {
            kept.addFirst(unit)
            if (joinedLength(kept.toList()) > limit) {
                kept.removeFirst()
                break
            }
        }
        return kept.toList()
    }

    private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")
    /** A sentence ends with a space after Latin punctuation, or with no space after the Han, kana, Devanagari and Arabic marks. */
    private val SENTENCE_BREAK = Regex("(?<=[.!?])\\s+|(?<=[。！？।؟])\\s*")
    private val WHITESPACE = Regex("\\s+")
}
