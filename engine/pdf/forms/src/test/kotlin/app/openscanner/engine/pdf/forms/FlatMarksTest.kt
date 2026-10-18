// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FlatMarksTest {
    private val box = PdfRect(100f, 200f, 160f, 216f)

    @Test
    fun `text becomes one free text annotation holding the text in the box`() {
        val marks = FlatMarks.text(page = 2, rect = box, text = "Jane Doe")
        assertThat(marks).hasSize(1)
        val mark = marks.single()
        assertThat(mark.kind).isEqualTo(AnnotationKind.FREE_TEXT)
        assertThat(mark.page).isEqualTo(2)
        assertThat(mark.rect).isEqualTo(box)
        assertThat(mark.contents).isEqualTo("Jane Doe")
        assertThat(mark.id).isEqualTo(0)
    }

    @Test
    fun `blank text and an empty box make no mark`() {
        assertThat(FlatMarks.text(0, box, "   ")).isEmpty()
        assertThat(FlatMarks.text(0, PdfRect(1f, 1f, 1f, 9f), "x")).isEmpty()
    }

    @Test
    fun `the font size is most of the box height and stays inside the printable range`() {
        assertThat(FlatMarks.fontSizeFor(20f)).isWithin(0.001f).of(16f)
        assertThat(FlatMarks.fontSizeFor(1f)).isWithin(0.001f).of(6f)
        assertThat(FlatMarks.fontSizeFor(500f)).isWithin(0.001f).of(72f)
        assertThat(FlatMarks.text(0, box, "x").single().fontSize).isWithin(0.001f).of(FlatMarks.fontSizeFor(16f))
    }

    @Test
    fun `a comb writes one character per cell, each in its own annotation`() {
        val marks = FlatMarks.comb(page = 0, rect = PdfRect(0f, 0f, 80f, 10f), count = 8, text = "ABC")
        assertThat(marks.map { it.contents }).containsExactly("A", "B", "C").inOrder()
        assertThat(marks[0].rect).isEqualTo(PdfRect(0f, 0f, 10f, 10f))
        assertThat(marks[1].rect).isEqualTo(PdfRect(10f, 0f, 20f, 10f))
        assertThat(marks[2].rect).isEqualTo(PdfRect(20f, 0f, 30f, 10f))
    }

    @Test
    fun `a comb with more characters than cells keeps only the first ones`() {
        val marks = FlatMarks.comb(page = 0, rect = PdfRect(0f, 0f, 20f, 10f), count = 2, text = "WXYZ")
        assertThat(marks.map { it.contents }).containsExactly("W", "X").inOrder()
    }

    @Test
    fun `a comb with no cells makes no marks`() {
        assertThat(FlatMarks.comb(0, box, count = 0, text = "A")).isEmpty()
        assertThat(FlatMarks.comb(0, box, count = 99, text = "A")).isEmpty()
    }

    @Test
    fun `a tick is one ink stroke of three points that all lie inside its box`() {
        val tick = FlatMarks.check(page = 1, rect = box)
        assertThat(tick.kind).isEqualTo(AnnotationKind.INK)
        assertThat(tick.strokes).hasSize(1)
        val points = tick.strokes.single()
        assertThat(points).hasSize(3)
        points.forEach { point ->
            assertThat(point.x).isAtLeast(box.left)
            assertThat(point.x).isAtMost(box.right)
            assertThat(point.y).isAtLeast(box.top)
            assertThat(point.y).isAtMost(box.bottom)
        }
        assertThat(tick.borderWidth).isAtLeast(1f)
        assertThat(tick.borderWidth).isAtMost(4f)
    }

    @Test
    fun `a cross is two strokes that cross at the middle of the box`() {
        val cross = FlatMarks.cross(page = 0, rect = box)
        assertThat(cross.kind).isEqualTo(AnnotationKind.INK)
        assertThat(cross.strokes).hasSize(2)
        val (a, b) = cross.strokes
        val midX = (box.left + box.right) / 2f
        val midY = (box.top + box.bottom) / 2f
        // Each diagonal passes through the middle of the box.
        assertThat((a.first().x + a.last().x) / 2f).isWithin(0.001f).of(midX)
        assertThat((a.first().y + a.last().y) / 2f).isWithin(0.001f).of(midY)
        assertThat((b.first().x + b.last().x) / 2f).isWithin(0.001f).of(midX)
        assertThat((b.first().y + b.last().y) / 2f).isWithin(0.001f).of(midY)
    }

    @Test
    fun `a dot is a filled circle with no border, centred in the box`() {
        val dot = FlatMarks.dot(page = 0, rect = box, color = PdfColor(1f, 0f, 0f))
        assertThat(dot.kind).isEqualTo(AnnotationKind.ELLIPSE)
        assertThat(dot.fill).isEqualTo(PdfColor(1f, 0f, 0f))
        assertThat(dot.borderWidth).isEqualTo(0f)
        assertThat((dot.rect.left + dot.rect.right) / 2f).isWithin(0.001f).of((box.left + box.right) / 2f)
        assertThat((dot.rect.top + dot.rect.bottom) / 2f).isWithin(0.001f).of((box.top + box.bottom) / 2f)
        assertThat(dot.rect.width).isLessThan(box.width)
    }

    @Test
    fun `a line runs along the bottom edge of the box from left to right`() {
        val line = FlatMarks.line(page = 0, rect = box)
        assertThat(line.kind).isEqualTo(AnnotationKind.LINE)
        assertThat(line.vertices).hasSize(2)
        assertThat(line.vertices[0].x).isEqualTo(box.left)
        assertThat(line.vertices[1].x).isEqualTo(box.right)
        assertThat(line.vertices.map { it.y }).containsExactly(box.bottom, box.bottom)
    }

    @Test
    fun `a new mark is placed at the tap with its default size for its kind`() {
        val text = FlatMarks.defaultRect(FlatMarkKind.TEXT, 10f, 20f)
        assertThat(text).isEqualTo(PdfRect(10f, 20f, 10f + FlatMarks.TEXT_WIDTH, 20f + FlatMarks.TEXT_HEIGHT))
        val check = FlatMarks.defaultRect(FlatMarkKind.CHECK, 10f, 20f)
        assertThat(check.width).isEqualTo(FlatMarks.MARK_SIZE)
        assertThat(check.height).isEqualTo(FlatMarks.MARK_SIZE)
        val comb = FlatMarks.defaultRect(FlatMarkKind.COMB_TEXT, 0f, 0f, combCount = 6)
        assertThat(comb.width).isEqualTo(6 * FlatMarks.TEXT_HEIGHT)
        val line = FlatMarks.defaultRect(FlatMarkKind.LINE, 0f, 0f)
        assertThat(line.width).isEqualTo(FlatMarks.LINE_LENGTH)
    }

    @Test
    fun `a comb placed with no count is one cell wide, never zero`() {
        val rect = FlatMarks.defaultRect(FlatMarkKind.COMB_TEXT, 0f, 0f, combCount = 0)
        assertThat(rect.width).isEqualTo(FlatMarks.TEXT_HEIGHT)
    }

    @Test
    fun `every mark kind has a default rectangle with area`() {
        FlatMarkKind.entries.forEach { kind ->
            assertThat(FlatMarks.defaultRect(kind, 5f, 5f, combCount = 4).isEmpty).isFalse()
        }
    }
}
