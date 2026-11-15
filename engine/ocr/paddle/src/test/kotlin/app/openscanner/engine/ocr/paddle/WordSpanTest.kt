// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WordSpanTest {
    @Test
    fun `two words share a narrow space half each`() {
        // The first word was read at steps 4..9, the second at 14..20: four steps of space between 10 and 14.
        val first = WordSpan.of(first = 4, last = 9, previousLast = null, nextFirst = 14, steps = 40)
        val second = WordSpan.of(first = 14, last = 20, previousLast = 9, nextFirst = null, steps = 40)

        assertThat(first.second).isEqualTo(12f)
        assertThat(second.first).isEqualTo(12f)
    }

    @Test
    fun `a wider space goes to the word on the left, whose last letter may be a wide one`() {
        // Six steps of space between 10 and 16: the word on the right takes two, the word on the left the other four.
        val first = WordSpan.of(first = 4, last = 9, previousLast = null, nextFirst = 16, steps = 40)
        val second = WordSpan.of(first = 16, last = 20, previousLast = 9, nextFirst = null, steps = 40)

        assertThat(first.second).isEqualTo(14f)
        assertThat(second.first).isEqualTo(14f)
    }

    @Test
    fun `a word does not grow across the space between two columns`() {
        // Twenty steps apart: each word takes only its reach.
        val left = WordSpan.of(first = 2, last = 7, previousLast = null, nextFirst = 28, steps = 40)
        val right = WordSpan.of(first = 28, last = 33, previousLast = 7, nextFirst = null, steps = 40)

        assertThat(left.second).isEqualTo(8f + WordSpan.REACH_AFTER)
        assertThat(right.first).isEqualTo(28f - WordSpan.REACH_BEFORE)
    }

    @Test
    fun `the first and last word reach past the steps they were read at`() {
        val only = WordSpan.of(first = 1, last = 38, previousLast = null, nextFirst = null, steps = 40)

        // Past the line's own box at both ends: the letter's edge is outside the step it was read at.
        assertThat(only.first).isEqualTo(1f - WordSpan.REACH_BEFORE)
        assertThat(only.second).isEqualTo(39f + WordSpan.REACH_AFTER)
    }

    @Test
    fun `words read at touching steps meet where they touch and never cross`() {
        val first = WordSpan.of(first = 0, last = 5, previousLast = null, nextFirst = 6, steps = 12)
        val second = WordSpan.of(first = 6, last = 11, previousLast = 5, nextFirst = null, steps = 12)

        assertThat(first.second).isEqualTo(6f)
        assertThat(second.first).isEqualTo(6f)
    }

    /** A strip's column ink: [loud] ranges of columns hold letters, the rest is paper. */
    private fun ink(width: Int, vararg loud: IntRange) = FloatArray(width) { x -> if (loud.any { x in it }) 0.8f else 0.02f }

    @Test
    fun `the pixels decide where a word's ink ends, and two words share the space between them`() {
        // Two words whose ink is at columns 10..49 and 60..99; the steps (8 pixels each) were read well inside them.
        val spans = WordSpan.along(listOf(2..4, 9..10), steps = 14, ink = ink(110, 10..49, 60..99), stepPx = 8f)

        // The first starts a step before its ink and ends in the middle of the space; the second mirrors it.
        assertThat(spans[0].first).isWithin(0.001f).of(2f / 110f)
        assertThat(spans[0].second).isWithin(0.001f).of(55f / 110f)
        assertThat(spans[1].first).isWithin(0.001f).of(55f / 110f)
        assertThat(spans[1].second).isWithin(0.001f).of(108f / 110f)
    }

    @Test
    fun `across a wide space each word takes one step past its ink`() {
        val spans = WordSpan.along(listOf(2..4, 20..22), steps = 30, ink = ink(240, 10..49, 150..199), stepPx = 8f)

        assertThat(spans[0].second).isWithin(0.001f).of(58f / 240f)
        assertThat(spans[1].first).isWithin(0.001f).of(142f / 240f)
    }

    @Test
    fun `a gap between two letters of a word does not end the word`() {
        // Two blank columns inside the first word (40, 41): narrower than a space.
        val spans = WordSpan.along(listOf(2..3, 9..10), steps = 14, ink = ink(110, 10..39, 42..49, 60..99), stepPx = 8f)

        assertThat(spans[0].second).isWithin(0.001f).of(55f / 110f)
    }

    @Test
    fun `a strip with no blank columns falls back to the steps`() {
        // An underlined line: every column holds ink, so there is no contrast between columns to find a space by.
        val flat = FloatArray(112) { 0.5f }
        val spans = WordSpan.along(listOf(4..9, 14..20), steps = 40, ink = flat, stepPx = 8f)
        val first = WordSpan.of(first = 4, last = 9, previousLast = null, nextFirst = 14, steps = 40)

        assertThat(spans[0].first).isWithin(0.001f).of(first.first / 40f)
        assertThat(spans[0].second).isWithin(0.001f).of(first.second / 40f)
    }

    @Test
    fun `a word is never narrower than the steps it was read at`() {
        // The steps ran on into the space after the word (columns 50..63 are blank and the last step ends at 64).
        val spans = WordSpan.along(listOf(2..7), steps = 14, ink = ink(110, 10..49), stepPx = 8f)

        assertThat(spans[0].second * 110f).isAtLeast(64f)
    }

    @Test
    fun `no words give no spans`() {
        assertThat(WordSpan.along(emptyList(), steps = 10, ink = null, stepPx = 0f)).isEmpty()
    }

    @Test
    fun `neighbours never overlap whatever the space between them`() {
        for (gap in 0..30) {
            val left = WordSpan.of(first = 0, last = 9, previousLast = null, nextFirst = 10 + gap, steps = 80)
            val right = WordSpan.of(first = 10 + gap, last = 20 + gap, previousLast = 9, nextFirst = null, steps = 80)
            assertThat(left.second).isAtMost(right.first)
        }
    }
}
