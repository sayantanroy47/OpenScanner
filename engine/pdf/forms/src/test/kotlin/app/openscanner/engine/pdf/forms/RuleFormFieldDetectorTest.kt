// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.DrawnBoxKind
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RuleFormFieldDetectorTest {
    /** A page's characters, each [CHAR_WIDTH] points wide and [LINE_HEIGHT] tall, laid out by [text] at a position. */
    private class Ink {
        val codes = ArrayList<Int>()
        val boxes = ArrayList<Float>()

        fun text(value: String, left: Float, top: Float, width: Float = CHAR_WIDTH, height: Float = LINE_HEIGHT): Ink {
            value.forEachIndexed { index, char ->
                codes += char.code
                boxes += left + index * width
                boxes += top
                boxes += left + (index + 1) * width
                boxes += top + height
            }
            return this
        }

        fun toText(): PdfPageText = PdfPageText(codes.toIntArray(), boxes.toFloatArray())
    }

    private fun page(
        ink: Ink,
        drawn: List<PdfDrawnBox> = emptyList(),
        existing: List<PdfRect> = emptyList(),
        taken: Set<String> = emptySet(),
    ): DetectionPage = DetectionPage(
        page = 0,
        size = PdfSize(612f, 792f),
        text = ink.toText(),
        drawn = drawn,
        existingBoxes = existing,
        takenNames = taken,
    )

    private fun rectangle(left: Float, top: Float, right: Float, bottom: Float) =
        PdfDrawnBox(PdfRect(left, top, right, bottom), DrawnBoxKind.RECTANGLE)

    private fun line(left: Float, y: Float, right: Float) = PdfDrawnBox(PdfRect(left, y, right, y), DrawnBoxKind.LINE)

    private val detector = RuleFormFieldDetector()

    @Test
    fun `a run of underscores after a label is a text field named after the label`() {
        val ink = Ink().text("Name", 10f, 100f).text("______", 40f, 100f)
        val proposals = detector.detect(page(ink))
        assertThat(proposals).hasSize(1)
        val proposal = proposals.single()
        assertThat(proposal.kind).isEqualTo(FormDesignKind.TEXT)
        assertThat(proposal.label).isEqualTo("Name")
        assertThat(proposal.name).isEqualTo("name")
        assertThat(proposal.source).isEqualTo(ProposalSource.UNDERSCORES)
        assertThat(proposal.rect.left).isEqualTo(40f)
        assertThat(proposal.rect.right).isEqualTo(40f + 6 * CHAR_WIDTH)
    }

    @Test
    fun `a field on an underscored blank is at least a line tall`() {
        val ink = Ink().text("Name", 10f, 100f).text("___", 40f, 100f, height = 6f)
        val proposal = detector.detect(page(ink)).single()
        assertThat(proposal.rect.height).isAtLeast(12f)
    }

    @Test
    fun `two underscores are not a blank`() {
        val ink = Ink().text("Name", 10f, 100f).text("__", 40f, 100f)
        assertThat(detector.detect(page(ink))).isEmpty()
    }

    @Test
    fun `an underscored run with printed text in it is not a blank`() {
        val ink = Ink().text("Name", 10f, 100f).text("__X__", 40f, 100f)
        assertThat(detector.detect(page(ink))).isEmpty()
    }

    @Test
    fun `a square box with a label after it is a check box`() {
        val ink = Ink().text("Agree", 116f, 100f)
        val drawn = listOf(rectangle(100f, 100f, 112f, 112f))
        val proposal = detector.detect(page(ink, drawn)).single()
        assertThat(proposal.kind).isEqualTo(FormDesignKind.CHECKBOX)
        assertThat(proposal.label).isEqualTo("Agree")
        assertThat(proposal.name).isEqualTo("agree")
        assertThat(proposal.source).isEqualTo(ProposalSource.BOX)
    }

    @Test
    fun `a wide box with a label before it is a text field`() {
        val ink = Ink().text("Address", 10f, 100f)
        val drawn = listOf(rectangle(70f, 98f, 260f, 120f))
        val proposal = detector.detect(page(ink, drawn)).single()
        assertThat(proposal.kind).isEqualTo(FormDesignKind.TEXT)
        assertThat(proposal.label).isEqualTo("Address")
        assertThat(proposal.source).isEqualTo(ProposalSource.BOX)
    }

    @Test
    fun `a box with printed text inside it is a table cell, not a field`() {
        val ink = Ink().text("Total", 80f, 104f)
        val drawn = listOf(rectangle(70f, 98f, 260f, 120f))
        assertThat(detector.detect(page(ink, drawn))).isEmpty()
    }

    @Test
    fun `a box or line too small or too large to be a field is skipped`() {
        val drawn = listOf(
            rectangle(10f, 10f, 14f, 14f),
            rectangle(10f, 200f, 600f, 500f),
            rectangle(10f, 600f, 20f, 700f),
        )
        assertThat(detector.detect(page(Ink(), drawn))).isEmpty()
    }

    @Test
    fun `a box already covered by an existing field is not proposed again`() {
        val drawn = listOf(rectangle(70f, 98f, 260f, 120f))
        val existing = listOf(PdfRect(60f, 95f, 270f, 125f))
        assertThat(detector.detect(page(Ink(), drawn, existing = existing))).isEmpty()
    }

    @Test
    fun `a horizontal line with a label on its left is an underlined text field`() {
        val ink = Ink().text("Email", 10f, 190f)
        val drawn = listOf(line(70f, 200f, 190f))
        val proposal = detector.detect(page(ink, drawn)).single()
        assertThat(proposal.source).isEqualTo(ProposalSource.LINE)
        assertThat(proposal.label).isEqualTo("Email")
        assertThat(proposal.rect.bottom).isEqualTo(200f)
        assertThat(proposal.rect.height).isEqualTo(14f)
    }

    @Test
    fun `a short line or a vertical line is not a field`() {
        val drawn = listOf(line(10f, 200f, 20f), PdfDrawnBox(PdfRect(300f, 100f, 300f, 300f), DrawnBoxKind.LINE))
        assertThat(detector.detect(page(Ink(), drawn))).isEmpty()
    }

    @Test
    fun `a field labelled signature is proposed as a signature field`() {
        val ink = Ink().text("Signature", 10f, 100f)
        val drawn = listOf(rectangle(100f, 98f, 300f, 130f))
        val proposal = detector.detect(page(ink, drawn)).single()
        assertThat(proposal.kind).isEqualTo(FormDesignKind.SIGNATURE)
        assertThat(proposal.name).isEqualTo("signature")
    }

    @Test
    fun `the same blank found twice is proposed once, as the more confident find`() {
        val ink = Ink().text("Name", 10f, 100f).text("______", 40f, 100f)
        val drawn = listOf(rectangle(40f, 98f, 76f, 112f))
        val proposals = detector.detect(page(ink, drawn))
        assertThat(proposals).hasSize(1)
        assertThat(proposals.single().source).isEqualTo(ProposalSource.UNDERSCORES)
    }

    @Test
    fun `two fields with the same label get different names`() {
        val ink = Ink()
            .text("Name", 10f, 100f).text("______", 40f, 100f)
            .text("Name", 10f, 300f).text("______", 40f, 300f)
        val names = detector.detect(page(ink)).map { it.name }
        assertThat(names).containsExactly("name", "name_2").inOrder()
    }

    @Test
    fun `a name the form already uses is not given again`() {
        val ink = Ink().text("Name", 10f, 100f).text("______", 40f, 100f)
        val proposal = detector.detect(page(ink, taken = setOf("name"))).single()
        assertThat(proposal.name).isEqualTo("name_2")
    }

    @Test
    fun `proposals come in reading order, top to bottom and then left to right`() {
        val ink = Ink()
            .text("Second", 10f, 300f).text("______", 60f, 300f)
            .text("First", 10f, 100f).text("______", 60f, 100f)
        val names = detector.detect(page(ink)).map { it.name }
        assertThat(names).containsExactly("first", "second").inOrder()
    }

    @Test
    fun `an unlabelled blank is named after its kind`() {
        val proposal = detector.detect(page(Ink().text("______", 40f, 100f))).single()
        assertThat(proposal.label).isEmpty()
        assertThat(proposal.name).isEqualTo("text_field")
    }

    @Test
    fun `a page with nothing to find proposes nothing`() {
        assertThat(detector.detect(page(Ink()))).isEmpty()
    }

    @Test
    fun `confidence is higher when the field has a label`() {
        val labelled = detector.detect(page(Ink().text("Name", 10f, 100f).text("______", 40f, 100f))).single()
        val unlabelled = detector.detect(page(Ink().text("______", 40f, 100f))).single()
        assertThat(labelled.confidence).isGreaterThan(unlabelled.confidence)
        assertThat(labelled.confidence).isAtMost(0.95f)
    }

    private companion object {
        const val CHAR_WIDTH: Float = 6f
        const val LINE_HEIGHT: Float = 10f
    }
}
