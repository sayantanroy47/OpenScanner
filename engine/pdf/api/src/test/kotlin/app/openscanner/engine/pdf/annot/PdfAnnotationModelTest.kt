// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfAnnotationModelTest {
    @Test
    fun every_kind_has_the_number_the_pdf_specification_gives_its_subtype() {
        assertThat(AnnotationKind.NOTE.pdfType).isEqualTo(0)
        assertThat(AnnotationKind.FREE_TEXT.pdfType).isEqualTo(2)
        assertThat(AnnotationKind.LINE.pdfType).isEqualTo(3)
        assertThat(AnnotationKind.RECTANGLE.pdfType).isEqualTo(4)
        assertThat(AnnotationKind.ELLIPSE.pdfType).isEqualTo(5)
        assertThat(AnnotationKind.HIGHLIGHT.pdfType).isEqualTo(8)
        assertThat(AnnotationKind.STRIKE_OUT.pdfType).isEqualTo(11)
        assertThat(AnnotationKind.INK.pdfType).isEqualTo(15)
    }

    @Test
    fun a_subtype_the_app_does_not_write_is_no_kind() {
        assertThat(AnnotationKind.fromPdfType(1)).isEqualTo(AnnotationKind.LINK)
        assertThat(AnnotationKind.fromPdfType(17)).isEqualTo(AnnotationKind.FILE_ATTACHMENT)
        assertThat(AnnotationKind.fromPdfType(14)).isNull()
        assertThat(AnnotationKind.fromPdfType(-1)).isNull()
    }

    @Test
    fun a_picture_is_a_stamp_with_the_stamp_number() {
        assertThat(AnnotationKind.STAMP.pdfType).isEqualTo(13)
        assertThat(AnnotationKind.fromPdfType(13)).isEqualTo(AnnotationKind.STAMP)
    }

    @Test
    fun a_picture_needs_bytes_and_a_positive_shape() {
        assertThat(PdfImage(byteArrayOf(1), 1.5f).aspect).isEqualTo(1.5f)
        assertThat(runCatching { PdfImage(ByteArray(0), 1f) }.isFailure).isTrue()
        assertThat(runCatching { PdfImage(byteArrayOf(1), 0f) }.isFailure).isTrue()
    }

    @Test
    fun a_picture_compares_by_identity_so_a_history_holds_one_copy() {
        val picture = PdfImage(byteArrayOf(1, 2, 3), 1f)
        val first = PdfAnnotation(id = 1, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(0f, 0f, 1f, 1f), image = picture)
        assertThat(first.copy(id = 2)).isNotEqualTo(first.copy(id = 2, image = PdfImage(byteArrayOf(1, 2, 3), 1f)))
        assertThat(first.copy(id = 2).image).isSameInstanceAs(picture)
    }

    @Test
    fun the_text_markups_are_the_four_quad_kinds() {
        val markups = AnnotationKind.entries.filter { it.isTextMarkup }
        assertThat(markups).containsExactly(
            AnnotationKind.HIGHLIGHT,
            AnnotationKind.UNDERLINE,
            AnnotationKind.SQUIGGLY,
            AnnotationKind.STRIKE_OUT,
        )
    }

    @Test
    fun the_kinds_with_a_border_line_are_the_shapes_the_lines_and_ink() {
        val bordered = AnnotationKind.entries.filter { it.hasBorder }
        assertThat(bordered).containsExactly(
            AnnotationKind.LINE,
            AnnotationKind.RECTANGLE,
            AnnotationKind.ELLIPSE,
            AnnotationKind.POLYGON,
            AnnotationKind.POLYLINE,
            AnnotationKind.INK,
        )
    }

    @Test
    fun a_new_annotation_has_a_solid_border_and_a_copy_can_make_it_dashed() {
        val shape = PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(0f, 0f, 9f, 9f))
        assertThat(shape.dashed).isFalse()
        val dashed = shape.copy(dashed = true)
        assertThat(dashed.dashed).isTrue()
        assertThat(dashed).isNotEqualTo(shape)
        assertThat(dashed.movedBy(2f, 3f).dashed).isTrue()
    }

    @Test
    fun an_unknown_line_ending_number_reads_as_no_ending() {
        assertThat(PdfLineEnding.fromPdfValue(4)).isEqualTo(PdfLineEnding.OPEN_ARROW)
        assertThat(PdfLineEnding.fromPdfValue(99)).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun a_colour_outside_zero_to_one_is_refused() {
        val refused = runCatching { PdfColor(1.5f, 0f, 0f) }
        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun a_quad_is_bounded_by_its_corners_whichever_way_they_are_ordered() {
        val quad = PdfQuad(PdfPoint(9f, 1f), PdfPoint(2f, 1f), PdfPoint(9f, 8f), PdfPoint(2f, 8f))
        assertThat(quad.bounds()).isEqualTo(PdfRect(2f, 1f, 9f, 8f))
    }

    @Test
    fun moving_an_annotation_moves_its_rectangle_quads_strokes_and_vertices_together() {
        val annotation = PdfAnnotation(
            id = 3,
            page = 1,
            kind = AnnotationKind.INK,
            rect = PdfRect(0f, 0f, 4f, 4f),
            quads = listOf(PdfQuad(PdfPoint(0f, 0f), PdfPoint(1f, 0f), PdfPoint(0f, 1f), PdfPoint(1f, 1f))),
            strokes = listOf(listOf(PdfPoint(1f, 1f), PdfPoint(2f, 2f))),
            vertices = listOf(PdfPoint(3f, 3f)),
        )
        val moved = annotation.movedBy(10f, 20f)
        assertThat(moved.rect).isEqualTo(PdfRect(10f, 20f, 14f, 24f))
        assertThat(moved.quads.single().upperLeft).isEqualTo(PdfPoint(10f, 20f))
        assertThat(moved.strokes.single().last()).isEqualTo(PdfPoint(12f, 22f))
        assertThat(moved.vertices.single()).isEqualTo(PdfPoint(13f, 23f))
        assertThat(moved.id).isEqualTo(3)
    }

    @Test
    fun an_annotation_takes_a_new_id_without_changing_anything_else() {
        val annotation = PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.NOTE, rect = PdfRect(0f, 0f, 1f, 1f))
        val written = annotation.withId(42)
        assertThat(written.id).isEqualTo(42)
        assertThat(written.copy(id = 0)).isEqualTo(annotation)
    }

    @Test
    fun an_opacity_outside_zero_to_one_is_refused() {
        val refused = runCatching {
            PdfAnnotation(id = 1, page = 0, kind = AnnotationKind.INK, rect = PdfRect(0f, 0f, 1f, 1f), opacity = 2f)
        }
        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun text_quads_give_back_the_quad_of_each_character() {
        val codes = intArrayOf('a'.code, PdfTextQuads.NEWLINE)
        val quads = FloatArray(16) { it.toFloat() }
        val text = PdfTextQuads(codes, quads)
        assertThat(text.size).isEqualTo(2)
        assertThat(text.quad(1).lowerRight).isEqualTo(PdfPoint(14f, 15f))
    }

    @Test
    fun text_quads_must_have_eight_values_for_every_character() {
        val refused = runCatching { PdfTextQuads(intArrayOf(65), FloatArray(7)) }
        assertThat(refused.isFailure).isTrue()
    }
}
