// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TextChunkerTest {
    private fun sentence(n: Int, length: Int = 60): String {
        val words = "sentence $n"
        val filler = "x".repeat((length - words.length - 2).coerceAtLeast(0))
        return "$words $filler."
    }

    @Test
    fun `blank text gives no chunks`() {
        assertThat(TextChunker.chunk("")).isEmpty()
        assertThat(TextChunker.chunk("   \n\n  \t ")).isEmpty()
    }

    @Test
    fun `a short page is one chunk with its whitespace collapsed`() {
        assertThat(TextChunker.chunk("Hello   world.\n  Second   line.")).containsExactly("Hello world. Second line.")
    }

    @Test
    fun `paragraphs are read as separate units and joined in order`() {
        val chunks = TextChunker.chunk("First paragraph here.\n\nSecond paragraph here.")

        assertThat(chunks).containsExactly("First paragraph here. Second paragraph here.")
    }

    @Test
    fun `a long page is cut into chunks no longer than the target`() {
        val text = (1..40).joinToString(" ") { sentence(it) }

        val chunks = TextChunker.chunk(text)

        assertThat(chunks.size).isGreaterThan(1)
        assertThat(chunks.all { it.length <= TextChunker.TARGET_CHARS }).isTrue()
    }

    @Test
    fun `no sentence is lost between the chunks`() {
        val sentences = (1..40).map { sentence(it) }
        val chunks = TextChunker.chunk(sentences.joinToString(" "))

        sentences.forEach { s -> assertThat(chunks.any { it.contains(s) }).isTrue() }
    }

    @Test
    fun `consecutive chunks share their boundary sentences, so a fact on the edge is in both`() {
        val sentences = (1..40).map { sentence(it) }

        val chunks = TextChunker.chunk(sentences.joinToString(" "), target = 700, overlap = 120)

        for (pair in chunks.zipWithNext()) {
            // The last whole sentence of the first chunk is the one the second is expected to open with.
            val lastOfFirst = pair.first.substring(pair.first.lastIndexOf("sentence "))
            assertThat(pair.second.startsWith(lastOfFirst)).isTrue()
        }
    }

    @Test
    fun `no overlap means no sentence appears in two chunks`() {
        val text = (1..30).joinToString(" ") { sentence(it) }

        val chunks = TextChunker.chunk(text, target = 300, overlap = 0)

        val numbers = chunks.flatMap { chunk -> Regex("sentence (\\d+) ").findAll(chunk).map { it.groupValues[1] }.toList() }
        assertThat(numbers.size).isEqualTo(30)
        assertThat(numbers.toSet().size).isEqualTo(30)
    }

    @Test
    fun `a single run of words with no punctuation is split on word boundaries`() {
        val word = "abcdefgh"
        val text = (1..300).joinToString(" ") { word }

        val chunks = TextChunker.chunk(text, target = 200, overlap = 20)

        assertThat(chunks.size).isGreaterThan(1)
        assertThat(chunks.all { it.length <= 200 }).isTrue()
        assertThat(chunks.all { chunk -> chunk.split(" ").all { it == word } }).isTrue()
    }

    @Test
    fun `a word longer than a whole chunk is cut into pieces no longer than the chunk, and no letter is lost`() {
        val giant = "z".repeat(50)

        val chunks = TextChunker.chunk("before $giant after", target = 20, overlap = 0)

        assertThat(chunks.all { it.length <= 20 }).isTrue()
        assertThat(chunks.joinToString("")).contains(giant)
    }

    @Test
    fun `Han text with no spaces is cut at its full stops, so no chunk runs past the target`() {
        val text = "一二三四五六七八九十。".repeat(40)

        val chunks = TextChunker.chunk(text, target = 50, overlap = 0)

        assertThat(chunks.size).isGreaterThan(1)
        assertThat(chunks.all { it.length <= 50 }).isTrue()
        assertThat(chunks.joinToString("").replace(" ", "")).isEqualTo(text)
    }

    @Test
    fun `chunks come out in reading order`() {
        val chunks = TextChunker.chunk((1..30).joinToString(" ") { sentence(it) }, target = 200, overlap = 40)

        val numbers = chunks.map { chunk -> Regex("sentence (\\d+)").findAll(chunk).first().groupValues[1].toInt() }
        assertThat(numbers).isInOrder()
    }

    @Test
    fun `a target that is not positive is refused`() {
        val thrown = runCatching { TextChunker.chunk("text", target = 0, overlap = 0) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `an overlap as large as the target is refused`() {
        val thrown = runCatching { TextChunker.chunk("text", target = 50, overlap = 50) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a negative overlap is refused`() {
        val thrown = runCatching { TextChunker.chunk("text", target = 50, overlap = -1) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `the default sizes are the ones the index is documented with`() {
        assertThat(TextChunker.TARGET_CHARS).isEqualTo(700)
        assertThat(TextChunker.OVERLAP_CHARS).isEqualTo(120)
    }
}
