// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The words a redaction box takes out whole (DT5-A5-02): every word it touches, even by one glyph's edge, and none it does not touch.
 * The characters are laid out as MuPDF lists them: code, left, top, right, bottom in page space, a -1 row after each line.
 */
class RedactionWordsTest {
    /** One line of [text] from [x], each character [advance] points wide, between [top] and [bottom], then the line's end. */
    private fun line(text: String, x: Float, top: Float, bottom: Float, advance: Float): List<Float> {
        val rows = ArrayList<Float>()
        var left = x
        text.codePoints().forEach { code ->
            rows += listOf(code.toFloat(), left, top, left + advance, bottom)
            left += advance
        }
        rows += listOf(RedactionWords.LINE_END.toFloat(), 0f, 0f, 0f, 0f)
        return rows
    }

    private fun page(vararg lines: List<Float>): FloatArray = lines.flatMap { it }.toFloatArray()

    /** The x of each point the redaction takes out. */
    private fun xs(points: FloatArray): List<Float> = points.filterIndexed { index, _ -> index % 2 == 0 }

    @Test
    fun a_box_over_the_middle_of_a_word_takes_the_whole_word_and_not_its_neighbours() {
        // alpha 0..25, bravo 30..55, charlie 60..95.
        val chars = page(line("alpha bravo charlie", 0f, 10f, 20f, 5f))

        val points = RedactionWords.points(chars, left = 40f, top = 12f, right = 45f, bottom = 18f)

        assertThat(xs(points)).containsExactly(32.5f, 37.5f, 42.5f, 47.5f, 52.5f).inOrder()
        assertThat(points.toList().filterIndexed { index, _ -> index % 2 == 1 }.distinct()).containsExactly(15f)
    }

    @Test
    fun a_box_that_only_meets_the_edge_of_a_word_still_takes_it_whole() {
        val chars = page(line("alpha bravo", 0f, 10f, 20f, 5f))

        // The box starts exactly where "alpha" ends: MuPDF's own test, which shrinks each glyph by a tenth, kept that last letter.
        val points = RedactionWords.points(chars, left = 25f, top = 0f, right = 28f, bottom = 30f)

        assertThat(xs(points)).containsExactly(2.5f, 7.5f, 12.5f, 17.5f, 22.5f).inOrder()
    }

    @Test
    fun the_newspaper_heading_case_takes_the_start_of_each_touched_word_too() {
        // DT5-A5-02: the box began just after "Roo" of "Rooster" and "Bri" of "Bring"; those letters were left in the file.
        val chars = page(
            line("Rooster World", 59f, 255f, 268f, 3f),
            line("Bring the kids", 58f, 266f, 279f, 3f),
            line("animals featuring", 57f, 280f, 292f, 3f),
        )

        val points = RedactionWords.points(chars, left = 69f, top = 259f, right = 204f, bottom = 276f)

        val xs = xs(points)
        assertThat(xs).contains(60.5f) // the R of Rooster
        assertThat(xs).contains(59.5f) // the B of Bring
        // Every letter of both lines goes (spaces are not words), and nothing of the line under the box.
        assertThat(xs).hasSize("RoosterWorld".length + "Bringthekids".length)
    }

    @Test
    fun a_box_that_touches_no_character_takes_nothing() {
        val chars = page(line("alpha", 0f, 10f, 20f, 5f))

        assertThat(RedactionWords.points(chars, left = 100f, top = 100f, right = 120f, bottom = 120f)).isEmpty()
        assertThat(RedactionWords.points(floatArrayOf(), left = 0f, top = 0f, right = 10f, bottom = 10f)).isEmpty()
    }

    @Test
    fun a_word_does_not_run_on_into_the_next_line() {
        val chars = page(line("abc", 0f, 10f, 20f, 5f), line("def", 15f, 10f, 20f, 5f))

        val points = RedactionWords.points(chars, left = 1f, top = 12f, right = 2f, bottom = 18f)

        assertThat(xs(points)).containsExactly(2.5f, 7.5f, 12.5f).inOrder()
    }

    @Test
    fun a_chinese_character_is_a_word_of_its_own() {
        val chars = page(line("中文字", 0f, 10f, 20f, 10f))

        val points = RedactionWords.points(chars, left = 12f, top = 12f, right = 14f, bottom = 18f)

        assertThat(xs(points)).containsExactly(15f)
    }

    @Test
    fun a_box_drawn_from_its_bottom_right_corner_is_the_same_box() {
        val chars = page(line("alpha bravo", 0f, 10f, 20f, 5f))

        val forward = RedactionWords.points(chars, left = 40f, top = 12f, right = 45f, bottom = 18f)
        val backward = RedactionWords.points(chars, left = 45f, top = 18f, right = 40f, bottom = 12f)

        assertThat(backward.toList()).isEqualTo(forward.toList())
    }

    @Test
    fun a_box_over_the_lower_half_of_two_words_gives_the_whole_box_of_each() {
        // DT6-A5a: a low, thin box over "adorable" and the start of "barnyard" left the upper halves of both readable in the scan.
        // see 0..15, the 20..35, adorable 40..80, barnyard 85..125, sheep 130..155.
        val chars = page(line("see the adorable barnyard sheep", 0f, 10f, 22f, 5f))

        val regions = RedactionWords.regions(chars, left = 50f, top = 17f, right = 92f, bottom = 21f)

        assertThat(regions.toList()).containsExactly(40f, 10f, 80f, 22f, 85f, 10f, 125f, 22f).inOrder()
    }

    @Test
    fun a_word_wholly_inside_the_box_adds_no_region_and_an_untouched_word_none_either() {
        val chars = page(line("alpha bravo charlie", 0f, 10f, 20f, 5f))

        // The box holds all of "bravo" (30..55) and touches nothing else.
        assertThat(RedactionWords.regions(chars, left = 28f, top = 5f, right = 57f, bottom = 25f).toList()).isEmpty()
        // A box in the space between two lines touches no word.
        assertThat(RedactionWords.regions(chars, left = 0f, top = 30f, right = 90f, bottom = 40f).toList()).isEmpty()
    }

    @Test
    fun a_touched_word_on_the_next_line_gets_its_own_region() {
        val chars = page(line("alpha bravo", 0f, 10f, 20f, 5f), line("delta", 30f, 22f, 32f, 5f))

        // The box runs down from inside "bravo" into the top of "delta".
        val regions = RedactionWords.regions(chars, left = 40f, top = 15f, right = 45f, bottom = 24f)

        assertThat(regions.toList()).containsExactly(30f, 10f, 55f, 20f, 30f, 22f, 55f, 32f).inOrder()
    }

    @Test
    fun spaces_of_every_kind_end_a_word() {
        assertThat(RedactionWords.isSeparator(' '.code)).isTrue()
        assertThat(RedactionWords.isSeparator(0x00A0)).isTrue()
        assertThat(RedactionWords.isSeparator(0x3000)).isTrue()
        assertThat(RedactionWords.isSeparator(0x200B)).isTrue()
        assertThat(RedactionWords.isSeparator('a'.code)).isFalse()
        assertThat(RedactionWords.standsAlone('漢'.code)).isTrue()
        assertThat(RedactionWords.standsAlone('a'.code)).isFalse()
    }
}
