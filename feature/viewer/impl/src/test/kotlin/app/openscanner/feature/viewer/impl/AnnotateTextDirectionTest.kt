// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfTextQuads
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The markup a text selection writes on a line of text, for a line that runs left to right and one that runs right to left (A7b-008). */
class AnnotateTextDirectionTest {
    /** Five characters on one line; character [i] starts at [leftOf] (i) and is ten points wide, twelve points high. */
    private fun line(leftOf: (Int) -> Float): PdfTextQuads {
        val codes = "hello".codePoints().toArray()
        val quads = FloatArray(codes.size * 8)
        codes.indices.forEach { index ->
            val left = leftOf(index)
            val at = 8 * index
            quads[at] = left
            quads[at + 1] = 0f
            quads[at + 2] = left + 10f
            quads[at + 3] = 0f
            quads[at + 4] = left
            quads[at + 5] = 12f
            quads[at + 6] = left + 10f
            quads[at + 7] = 12f
        }
        return PdfTextQuads(codes, quads)
    }

    @Test
    fun a_left_to_right_line_is_one_box_from_its_first_character_to_its_last() {
        val text = line { it * 10f }
        val quad = AnnotateTextSelection.quadsBetween(text, 0, 4).single()
        assertThat(quad.upperLeft.x).isWithin(1e-4f).of(0f)
        assertThat(quad.upperRight.x).isWithin(1e-4f).of(50f)
        assertThat(quad.lowerLeft.x).isWithin(1e-4f).of(0f)
        assertThat(quad.lowerRight.x).isWithin(1e-4f).of(50f)
    }

    @Test
    fun a_right_to_left_line_is_one_box_with_its_left_corners_on_the_left_and_no_twisted_corners() {
        // Characters 0 to 4 run leftwards: character 0 is the rightmost, at x 100 to 110, and character 4 the leftmost, at 60 to 70.
        val text = line { 100f - it * 10f }
        val quad = AnnotateTextSelection.quadsBetween(text, 0, 4).single()
        assertThat(quad.upperLeft.x).isWithin(1e-4f).of(60f)
        assertThat(quad.upperRight.x).isWithin(1e-4f).of(110f)
        assertThat(quad.lowerLeft.x).isWithin(1e-4f).of(60f)
        assertThat(quad.lowerRight.x).isWithin(1e-4f).of(110f)
        assertThat(quad.upperLeft.x).isLessThan(quad.upperRight.x)
        assertThat(quad.lowerLeft.x).isLessThan(quad.lowerRight.x)
    }

    @Test
    fun a_single_character_on_a_right_to_left_line_is_its_own_box() {
        val text = line { 100f - it * 10f }
        val quad = AnnotateTextSelection.quadsBetween(text, 2, 2).single()
        assertThat(quad.upperLeft.x).isWithin(1e-4f).of(80f)
        assertThat(quad.upperRight.x).isWithin(1e-4f).of(90f)
    }
}
