// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NearbyLabelsTest {
    /** Lays [text] out on one line from [x0], each character [CHAR_WIDTH] points wide and [LINE_HEIGHT] points tall at [top]. */
    private fun layout(text: String, x0: Float, top: Float): List<PageWord> {
        val codes = IntArray(text.length) { text[it].code }
        val boxes = FloatArray(4 * text.length)
        for (i in text.indices) {
            boxes[4 * i] = x0 + i * CHAR_WIDTH
            boxes[4 * i + 1] = top
            boxes[4 * i + 2] = x0 + (i + 1) * CHAR_WIDTH
            boxes[4 * i + 3] = top + LINE_HEIGHT
        }
        return NearbyLabels.words(codes, boxes)
    }

    private val field = PdfRect(100f, 100f, 200f, 112f)

    @Test
    fun `words are the runs of characters between spaces, with the union of their boxes`() {
        val words = layout("Full name", 0f, 0f)
        assertThat(words.map { it.text }).containsExactly("Full", "name").inOrder()
        assertThat(words[0].box).isEqualTo(PdfRect(0f, 0f, 20f, LINE_HEIGHT))
        assertThat(words[1].box).isEqualTo(PdfRect(25f, 0f, 45f, LINE_HEIGHT))
    }

    @Test
    fun `a line break ends a word as a space does`() {
        val codes = intArrayOf('A'.code, PdfPageText.NEWLINE, 'B'.code)
        val boxes = floatArrayOf(0f, 0f, 5f, 10f, 0f, 0f, 0f, 0f, 0f, 12f, 5f, 22f)
        assertThat(NearbyLabels.words(codes, boxes).map { it.text }).containsExactly("A", "B").inOrder()
    }

    @Test
    fun `a character with an empty box does not make a word`() {
        val codes = intArrayOf('A'.code)
        val boxes = floatArrayOf(0f, 0f, 0f, 0f)
        assertThat(NearbyLabels.words(codes, boxes)).isEmpty()
    }

    @Test
    fun `the label is the words on the field's line to its left, in reading order`() {
        val words = layout("Full name", 0f, 101f)
        assertThat(NearbyLabels.labelFor(field, words)).isEqualTo("Full name")
    }

    @Test
    fun `a single word to the left is the label`() {
        assertThat(NearbyLabels.labelFor(field, layout("Name", 40f, 101f))).isEqualTo("Name")
    }

    @Test
    fun `the label stops at a wide gap, so a word further off is not part of it`() {
        val words = layout("Total", 0f, 101f) + layout("Name", 60f, 101f)
        assertThat(NearbyLabels.labelFor(field, words)).isEqualTo("Name")
    }

    @Test
    fun `with nothing to the left, the nearest line above that overlaps the field is the label`() {
        val words = layout("Amount", 100f, 80f)
        assertThat(NearbyLabels.labelFor(field, words)).isEqualTo("Amount")
    }

    @Test
    fun `a line far above the field is not its label`() {
        val words = layout("Heading", 100f, 40f)
        assertThat(NearbyLabels.labelFor(field, words)).isNull()
    }

    @Test
    fun `words on the same line but far to the left are not the label`() {
        // Ends 185 points left of the field, beyond the 140 a label may be away.
        val words = layout("Far", -100f, 101f)
        assertThat(NearbyLabels.labelFor(field, words)).isNull()
    }

    @Test
    fun `words on another line to the left are not the label`() {
        val words = layout("Other", 40f, 200f)
        assertThat(NearbyLabels.labelFor(field, words)).isNull()
    }

    @Test
    fun `a field with no words near it has no label`() {
        assertThat(NearbyLabels.labelFor(field, emptyList())).isNull()
    }

    @Test
    fun `an empty field has no label`() {
        assertThat(NearbyLabels.labelFor(PdfRect(10f, 10f, 10f, 20f), layout("Name", 0f, 10f))).isNull()
    }

    @Test
    fun `a long label is kept to its first sixty characters`() {
        val long = "a".repeat(70)
        val label = NearbyLabels.labelFor(PdfRect(400f, 100f, 500f, 112f), layout(long, 0f, 101f))
        assertThat(label).hasLength(NearbyLabels.MAX_LENGTH)
    }

    private companion object {
        const val CHAR_WIDTH = 5f
        const val LINE_HEIGHT = 10f
    }
}
