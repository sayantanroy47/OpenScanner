// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The codec between annotations and the native arrays (M3 3.3, FR-ANN-006): every layout, and every odd value it must survive. */
class PdfAnnotationCodecTest {
    private fun annotation(
        kind: AnnotationKind,
        id: Int = 7,
        rect: PdfRect = PdfRect(10f, 20f, 110f, 70f),
        color: PdfColor = PdfColor(0.2f, 0.4f, 0.6f),
        contents: String = "",
        quads: List<PdfQuad> = emptyList(),
        strokes: List<List<PdfPoint>> = emptyList(),
        vertices: List<PdfPoint> = emptyList(),
        lineEnding: PdfLineEnding = PdfLineEnding.NONE,
        fill: PdfColor? = null,
        border: Float = 2f,
        opacity: Float = 0.5f,
        fontSize: Float = 12f,
    ) = PdfAnnotation(
        id = id,
        page = 3,
        kind = kind,
        rect = rect,
        color = color,
        opacity = opacity,
        borderWidth = border,
        fill = fill,
        contents = contents,
        quads = quads,
        strokes = strokes,
        vertices = vertices,
        lineEnding = lineEnding,
        fontSize = fontSize,
    )

    private fun quad(left: Float, top: Float, right: Float, bottom: Float) =
        PdfQuad(PdfPoint(left, top), PdfPoint(right, top), PdfPoint(left, bottom), PdfPoint(right, bottom))

    /** The raw array the native `annotations` call would give for one write: the same values, in the same layout. */
    private fun rawOf(annotation: PdfAnnotation): Array<Any?> {
        val write = PdfAnnotationCodec.encode(annotation)
        val raw = arrayOfNulls<Any?>(PdfAnnotationCodec.STRIDE)
        raw[0] = write.id
        raw[1] = write.type
        raw[2] = write.rect
        raw[3] = write.color
        raw[4] = write.opacity
        raw[5] = write.contents
        raw[6] = write.quads
        raw[7] = write.points
        raw[8] = write.strokes
        raw[9] = write.border
        raw[10] = write.interior
        raw[11] = write.lineEnding
        raw[12] = write.fontSize
        val review = write.review
        raw[13] = review.lineStart
        raw[14] = if (review.cloudy) 1 else 0
        raw[15] = review.callout
        raw[16] = review.author
        raw[17] = review.inReplyTo
        raw[18] = review.state
        raw[19] = review.linkUri
        raw[20] = review.linkPage
        raw[21] = review.stampName
        raw[22] = review.attachmentName
        raw[23] = review.attachmentType
        raw[24] = review.attachmentBytes
        raw[25] = if (review.dashed) 1 else 0
        return raw
    }

    @Test
    fun the_layout_has_the_review_values_after_the_font_size_and_the_dashes_last() {
        assertThat(PdfAnnotationCodec.STRIDE).isEqualTo(26)
    }

    @Test
    fun a_dashed_border_of_every_kind_with_a_border_line_comes_back_from_the_layout() {
        val bordered = listOf(
            annotation(AnnotationKind.RECTANGLE, fill = PdfColor(0.9f, 0.9f, 0.1f)),
            annotation(AnnotationKind.ELLIPSE),
            annotation(AnnotationKind.POLYGON, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(9f, 0f), PdfPoint(4f, 9f))),
            annotation(AnnotationKind.POLYLINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(4f, 9f), PdfPoint(9f, 2f))),
            annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(9f, 9f))),
            annotation(AnnotationKind.INK, strokes = listOf(listOf(PdfPoint(0f, 0f), PdfPoint(3f, 3f)))),
        ).map { it.copy(dashed = true) }
        for (original in bordered) {
            assertThat(PdfAnnotationCodec.encode(original).review.dashed).isTrue()
            val back = PdfAnnotationCodec.decode(rawOf(original), page = 3).single()
            assertThat(back).isEqualTo(original.copy(page = 3))
        }
    }

    @Test
    fun an_annotation_is_solid_unless_it_says_it_is_dashed() {
        val plain = annotation(AnnotationKind.RECTANGLE)
        assertThat(plain.dashed).isFalse()
        assertThat(PdfAnnotationCodec.encode(plain).review.dashed).isFalse()
        assertThat(NativeReviewWrite.NONE.dashed).isFalse()
    }

    @Test
    fun a_solid_shape_reads_back_solid() {
        val solid = annotation(AnnotationKind.ELLIPSE, border = 3f)
        val back = PdfAnnotationCodec.decode(rawOf(solid), page = 3).single()
        assertThat(back.dashed).isFalse()
        assertThat(back.borderWidth).isEqualTo(3f)
    }

    @Test
    fun a_cloud_and_dashes_are_carried_side_by_side() {
        val both = annotation(AnnotationKind.RECTANGLE).copy(cloudy = true, dashed = true)
        val back = PdfAnnotationCodec.decode(rawOf(both), page = 3).single()
        assertThat(back.cloudy).isTrue()
        assertThat(back.dashed).isTrue()
    }

    @Test
    fun dashes_are_not_written_for_a_kind_without_a_border_line() {
        val kinds = listOf(
            AnnotationKind.NOTE,
            AnnotationKind.FREE_TEXT,
            AnnotationKind.HIGHLIGHT,
            AnnotationKind.STAMP,
            AnnotationKind.LINK,
            AnnotationKind.FILE_ATTACHMENT,
        )
        for (kind in kinds) {
            val write = PdfAnnotationCodec.encode(annotation(kind).copy(dashed = true))
            assertThat(write.review.dashed).isFalse()
        }
    }

    @Test
    fun a_dashed_value_on_a_kind_without_a_border_line_in_the_layout_is_ignored() {
        val raw = rawOf(annotation(AnnotationKind.NOTE)).also { it[25] = 1 }
        assertThat(PdfAnnotationCodec.decode(raw, page = 3).single().dashed).isFalse()
    }

    @Test
    fun a_missing_or_odd_dashed_value_reads_as_solid() {
        val missing = rawOf(annotation(AnnotationKind.RECTANGLE).copy(dashed = true)).also { it[25] = null }
        assertThat(PdfAnnotationCodec.decode(missing, page = 3).single().dashed).isFalse()
        val odd = rawOf(annotation(AnnotationKind.RECTANGLE)).also { it[25] = 7 }
        assertThat(PdfAnnotationCodec.decode(odd, page = 3).single().dashed).isFalse()
    }

    @Test
    fun a_reply_keeps_its_parent_reviewer_status_and_author_through_the_layout() {
        val reply = annotation(AnnotationKind.NOTE, id = 9).copy(
            inReplyTo = 4,
            author = "Ben Ö",
            contents = "agreed",
            status = ReviewStatus.ACCEPTED,
        )
        val decoded = PdfAnnotationCodec.decode(rawOf(reply), page = 3).single()
        assertThat(decoded).isEqualTo(reply.copy(page = 3))
    }

    @Test
    fun a_cloud_and_a_callout_and_the_line_start_come_back_from_the_layout() {
        val callout = annotation(AnnotationKind.FREE_TEXT).copy(
            cloudy = true,
            callout = listOf(PdfPoint(1f, 2f), PdfPoint(3f, 4f), PdfPoint(5f, 6f)),
        )
        val line = annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(5f, 6f))).copy(
            lineStart = PdfLineEnding.SQUARE,
            lineEnding = PdfLineEnding.SLASH,
        )
        val decoded = PdfAnnotationCodec.decode(arrayOf<Any?>(*rawOf(callout), *rawOf(line)), page = 3)
        assertThat(decoded).containsExactly(callout.copy(page = 3), line.copy(page = 3)).inOrder()
    }

    @Test
    fun a_link_keeps_its_uri_or_its_page() {
        val uri = annotation(AnnotationKind.LINK).copy(linkUri = "https://example.com/x")
        val page = annotation(AnnotationKind.LINK, id = 8).copy(linkPage = 2)
        assertThat(PdfAnnotationCodec.decode(rawOf(uri), page = 3).single().linkUri).isEqualTo("https://example.com/x")
        assertThat(PdfAnnotationCodec.decode(rawOf(page), page = 3).single().linkPage).isEqualTo(2)
    }

    @Test
    fun a_link_with_no_review_values_in_the_layout_has_no_page_and_no_uri() {
        val raw = arrayOfNulls<Any?>(PdfAnnotationCodec.STRIDE)
        raw[0] = 5
        raw[1] = AnnotationKind.LINK.pdfType
        raw[2] = floatArrayOf(0f, 0f, 9f, 9f)
        val decoded = PdfAnnotationCodec.decode(raw, page = 0).single()
        assertThat(decoded.linkPage).isEqualTo(-1)
        assertThat(decoded.linkUri).isEmpty()
        assertThat(decoded.status).isEqualTo(ReviewStatus.NONE)
    }

    @Test
    fun a_review_state_index_the_enum_does_not_have_is_none() {
        val raw = rawOf(annotation(AnnotationKind.NOTE)).also { it[18] = 99 }
        assertThat(PdfAnnotationCodec.decode(raw, page = 3).single().status).isEqualTo(ReviewStatus.NONE)
    }

    @Test
    fun a_voice_comment_keeps_its_name_type_and_bytes_and_one_without_bytes_has_no_file() {
        val voice = annotation(AnnotationKind.FILE_ATTACHMENT).copy(
            attachment = PdfAttachment("note.m4a", "audio/mp4", byteArrayOf(1, 2, 3)),
        )
        val kept = PdfAnnotationCodec.decode(rawOf(voice), page = 3).single().attachment
        assertThat(kept?.name).isEqualTo("note.m4a")
        assertThat(kept?.mimeType).isEqualTo("audio/mp4")
        assertThat(kept?.bytes?.toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()

        val raw = rawOf(annotation(AnnotationKind.FILE_ATTACHMENT))
        assertThat(PdfAnnotationCodec.decode(raw, page = 3).single().attachment).isNull()
    }

    @Test
    fun a_listing_without_attachment_bytes_reads_them_only_when_asked() {
        val voice = annotation(AnnotationKind.FILE_ATTACHMENT).copy(
            attachment = PdfAttachment("note.m4a", "audio/mp4", byteArrayOf(1, 2, 3)),
        )
        // The native listing without bytes leaves slot 24 (the bytes) empty and keeps the name and type.
        val raw = rawOf(voice).also { it[24] = ByteArray(0) }
        val asked = mutableListOf<Int>()
        val decoded = PdfAnnotationCodec.decode(raw, page = 3) { id ->
            {
                asked += id
                byteArrayOf(7, 8)
            }
        }.single().attachment

        assertThat(decoded?.name).isEqualTo("note.m4a")
        assertThat(decoded?.isLoaded).isFalse()
        assertThat(asked).isEmpty()
        assertThat(decoded?.bytes?.toList()).containsExactly(7.toByte(), 8.toByte()).inOrder()
        // Read once, then kept.
        decoded?.bytes
        assertThat(asked).hasSize(1)
    }

    @Test
    fun a_stamp_keeps_its_standard_name() {
        val stamp = annotation(AnnotationKind.STAMP).copy(stampName = "Approved")
        assertThat(PdfAnnotationCodec.decode(rawOf(stamp), page = 3).single().stampName).isEqualTo("Approved")
    }

    @Test
    fun a_write_states_its_review_part_with_the_status_index_and_the_reply_number() {
        val reply = annotation(AnnotationKind.NOTE).copy(inReplyTo = 4, status = ReviewStatus.COMPLETED)
        val review = PdfAnnotationCodec.encode(reply).review
        assertThat(review.inReplyTo).isEqualTo(4)
        assertThat(review.state).isEqualTo(ReviewStatus.COMPLETED.ordinal)
        assertThat(review.linkPage).isEqualTo(-1)
    }

    @Test
    fun a_highlight_is_encoded_with_eight_values_a_quad_in_upper_left_upper_right_lower_left_lower_right_order() {
        val write = PdfAnnotationCodec.encode(annotation(AnnotationKind.HIGHLIGHT, quads = listOf(quad(1f, 2f, 3f, 4f))))
        assertThat(write.type).isEqualTo(AnnotationKind.HIGHLIGHT.pdfType)
        assertThat(write.quads.toList()).containsExactly(1f, 2f, 3f, 2f, 1f, 4f, 3f, 4f).inOrder()
    }

    @Test
    fun the_rectangle_is_written_as_left_top_right_bottom() {
        val write = PdfAnnotationCodec.encode(annotation(AnnotationKind.RECTANGLE))
        assertThat(write.rect.toList()).containsExactly(10f, 20f, 110f, 70f).inOrder()
    }

    @Test
    fun ink_is_written_as_all_its_points_and_the_count_of_each_stroke() {
        val strokes = listOf(
            listOf(PdfPoint(1f, 1f), PdfPoint(2f, 2f), PdfPoint(3f, 3f)),
            listOf(PdfPoint(9f, 9f)),
        )
        val write = PdfAnnotationCodec.encode(annotation(AnnotationKind.INK, strokes = strokes))
        assertThat(write.points.toList()).containsExactly(1f, 1f, 2f, 2f, 3f, 3f, 9f, 9f).inOrder()
        assertThat(write.strokes.toList()).containsExactly(3, 1).inOrder()
    }

    @Test
    fun a_line_is_written_as_its_two_ends_with_its_ending() {
        val write = PdfAnnotationCodec.encode(
            annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(5f, 6f)), lineEnding = PdfLineEnding.OPEN_ARROW),
        )
        assertThat(write.points.toList()).containsExactly(0f, 0f, 5f, 6f).inOrder()
        assertThat(write.lineEnding).isEqualTo(PdfLineEnding.OPEN_ARROW.pdfValue)
        assertThat(write.strokes).isEmpty()
    }

    @Test
    fun the_text_is_written_as_utf8_including_characters_outside_the_bmp() {
        val text = "café 📝"
        val write = PdfAnnotationCodec.encode(annotation(AnnotationKind.NOTE, contents = text))
        assertThat(write.contents.toString(Charsets.UTF_8)).isEqualTo(text)
    }

    @Test
    fun a_fill_is_written_when_there_is_one_and_empty_when_there_is_not() {
        val filled = PdfAnnotationCodec.encode(annotation(AnnotationKind.RECTANGLE, fill = PdfColor(1f, 0f, 0f)))
        assertThat(filled.interior.toList()).containsExactly(1f, 0f, 0f).inOrder()
        val plain = PdfAnnotationCodec.encode(annotation(AnnotationKind.RECTANGLE))
        assertThat(plain.interior).isEmpty()
    }

    @Test
    fun a_decoded_highlight_has_its_quads_its_kind_and_its_id() {
        val original = annotation(AnnotationKind.HIGHLIGHT, quads = listOf(quad(1f, 2f, 3f, 4f)), contents = "note")
        val decoded = PdfAnnotationCodec.decode(rawOf(original), page = 3).single()
        assertThat(decoded.id).isEqualTo(7)
        assertThat(decoded.kind).isEqualTo(AnnotationKind.HIGHLIGHT)
        assertThat(decoded.quads).containsExactly(quad(1f, 2f, 3f, 4f))
        assertThat(decoded.contents).isEqualTo("note")
        assertThat(decoded.page).isEqualTo(3)
    }

    @Test
    fun every_kind_the_app_writes_survives_a_round_trip_of_its_type_rect_colour_and_contents() {
        val kinds = listOf(
            annotation(AnnotationKind.NOTE, contents = "a note"),
            annotation(AnnotationKind.FREE_TEXT, contents = "a box", fontSize = 14f),
            annotation(AnnotationKind.RECTANGLE, fill = PdfColor(0.9f, 0.9f, 0.1f)),
            annotation(AnnotationKind.ELLIPSE),
            annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(9f, 9f))),
            annotation(AnnotationKind.HIGHLIGHT, quads = listOf(quad(0f, 0f, 9f, 9f))),
            annotation(AnnotationKind.UNDERLINE, quads = listOf(quad(0f, 0f, 9f, 9f))),
            annotation(AnnotationKind.SQUIGGLY, quads = listOf(quad(0f, 0f, 9f, 9f))),
            annotation(AnnotationKind.STRIKE_OUT, quads = listOf(quad(0f, 0f, 9f, 9f))),
            annotation(AnnotationKind.INK, strokes = listOf(listOf(PdfPoint(0f, 0f), PdfPoint(3f, 3f)))),
        )
        for (original in kinds) {
            val back = PdfAnnotationCodec.decode(rawOf(original), page = 3).single()
            assertThat(back.kind).isEqualTo(original.kind)
            assertThat(back.rect).isEqualTo(original.rect)
            assertThat(back.color).isEqualTo(original.color)
            assertThat(back.contents).isEqualTo(original.contents)
        }
    }

    @Test
    fun a_round_trip_keeps_the_strokes_and_the_vertices_of_ink_and_lines() {
        val ink = annotation(
            AnnotationKind.INK,
            strokes = listOf(listOf(PdfPoint(0f, 0f), PdfPoint(3f, 3f)), listOf(PdfPoint(5f, 5f))),
        )
        assertThat(PdfAnnotationCodec.decode(rawOf(ink), page = 0).single().strokes).isEqualTo(ink.strokes)
        val line = annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(1f, 2f), PdfPoint(3f, 4f)))
        assertThat(PdfAnnotationCodec.decode(rawOf(line), page = 0).single().vertices).isEqualTo(line.vertices)
    }

    @Test
    fun an_entry_with_no_id_is_skipped() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[0] = null
        assertThat(PdfAnnotationCodec.decode(raw, page = 0)).isEmpty()
    }

    @Test
    fun an_entry_of_a_kind_the_app_does_not_write_is_left_out() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[1] = 14 // a caret, which the app does not write
        assertThat(PdfAnnotationCodec.decode(raw, page = 0)).isEmpty()
    }

    @Test
    fun an_entry_with_a_rectangle_that_is_not_four_values_is_skipped() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[2] = floatArrayOf(1f, 2f, 3f)
        assertThat(PdfAnnotationCodec.decode(raw, page = 0)).isEmpty()
    }

    @Test
    fun a_partial_entry_at_the_end_of_the_array_is_ignored_and_the_whole_ones_are_kept() {
        val whole = rawOf(annotation(AnnotationKind.NOTE, id = 4))
        val raw = arrayOfNulls<Any?>(PdfAnnotationCodec.STRIDE + 5)
        whole.copyInto(raw)
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).map { it.id }).containsExactly(4)
    }

    @Test
    fun a_missing_text_reads_as_empty() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[5] = null
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().contents).isEmpty()
    }

    @Test
    fun a_gray_colour_reads_as_the_same_value_in_each_channel() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[3] = floatArrayOf(0.25f)
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().color).isEqualTo(PdfColor(0.25f, 0.25f, 0.25f))
    }

    @Test
    fun a_cmyk_colour_converts_to_rgb() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[3] = floatArrayOf(1f, 0f, 0f, 0f) // full cyan: no red
        val color = PdfAnnotationCodec.decode(raw, page = 0).single().color
        assertThat(color.red).isWithin(1e-5f).of(0f)
        assertThat(color.green).isWithin(1e-5f).of(1f)
        assertThat(color.blue).isWithin(1e-5f).of(1f)
    }

    @Test
    fun a_colour_with_a_count_the_app_does_not_read_falls_back_to_black() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[3] = floatArrayOf(0.1f, 0.2f)
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().color).isEqualTo(PdfColor.BLACK)
    }

    @Test
    fun out_of_range_and_not_a_number_values_are_brought_into_range_not_read_past() {
        val raw = rawOf(annotation(AnnotationKind.NOTE))
        raw[3] = floatArrayOf(2f, Float.NaN, -1f)
        raw[4] = 5f
        raw[9] = -3f
        val back = PdfAnnotationCodec.decode(raw, page = 0).single()
        assertThat(back.color).isEqualTo(PdfColor(1f, 0f, 0f))
        assertThat(back.opacity).isEqualTo(1f)
        assertThat(back.borderWidth).isEqualTo(0f)
    }

    @Test
    fun an_ink_stroke_count_that_runs_past_the_points_is_cut_short() {
        val raw = rawOf(annotation(AnnotationKind.INK, strokes = listOf(listOf(PdfPoint(0f, 0f), PdfPoint(1f, 1f)))))
        raw[8] = intArrayOf(2, 5)
        val back = PdfAnnotationCodec.decode(raw, page = 0).single()
        assertThat(back.strokes).hasSize(1)
        assertThat(back.strokes.single()).hasSize(2)
    }

    @Test
    fun a_quad_array_that_is_not_a_whole_number_of_quads_keeps_the_whole_ones() {
        val raw = rawOf(annotation(AnnotationKind.HIGHLIGHT, quads = listOf(quad(0f, 0f, 1f, 1f))))
        raw[6] = FloatArray(11) { it.toFloat() }
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().quads).hasSize(1)
    }

    @Test
    fun a_line_ending_the_app_does_not_know_reads_as_none() {
        val raw = rawOf(annotation(AnnotationKind.LINE, vertices = listOf(PdfPoint(0f, 0f), PdfPoint(1f, 1f))))
        raw[11] = 99
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().lineEnding).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun a_negative_font_size_reads_as_zero() {
        val raw = rawOf(annotation(AnnotationKind.FREE_TEXT))
        raw[12] = -4f
        assertThat(PdfAnnotationCodec.decode(raw, page = 0).single().fontSize).isEqualTo(0f)
    }

    @Test
    fun the_text_characters_come_back_with_their_quads() {
        val codes = intArrayOf('h'.code, 'i'.code, PdfTextQuads.NEWLINE)
        val quads = FloatArray(24) { it.toFloat() }
        val text = PdfAnnotationCodec.decodeQuads(arrayOf(codes, quads))
        assertThat(text.size).isEqualTo(3)
        assertThat(text.quad(1).upperLeft).isEqualTo(PdfPoint(8f, 9f))
    }

    @Test
    fun characters_whose_quads_do_not_match_them_are_refused_as_no_text() {
        val text = PdfAnnotationCodec.decodeQuads(arrayOf(intArrayOf(65, 66), FloatArray(8)))
        assertThat(text).isSameInstanceAs(PdfTextQuads.EMPTY)
    }

    @Test
    fun a_missing_text_array_is_no_text() {
        assertThat(PdfAnnotationCodec.decodeQuads(arrayOf())).isSameInstanceAs(PdfTextQuads.EMPTY)
    }

    @Test
    fun the_colour_of_none_is_no_colour() {
        assertThat(PdfAnnotationCodec.colorOf(null)).isNull()
        assertThat(PdfAnnotationCodec.colorOf(FloatArray(0))).isNull()
    }

    @Test
    fun a_picture_is_written_as_its_bytes_and_an_annotation_without_one_writes_none() {
        val picture = PdfImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01), 1.5f)
        val withPicture = PdfAnnotationCodec.encode(annotation(AnnotationKind.STAMP).copy(image = picture))
        assertThat(withPicture.type).isEqualTo(AnnotationKind.STAMP.pdfType)
        assertThat(withPicture.image.toList()).containsExactly(0xFF.toByte(), 0xD8.toByte(), 0x01.toByte()).inOrder()
        assertThat(PdfAnnotationCodec.encode(annotation(AnnotationKind.STAMP)).image).isEmpty()
    }

    @Test
    fun a_stamp_read_back_has_its_kind_and_rectangle_and_no_picture_in_memory() {
        val decoded = PdfAnnotationCodec.decode(rawOf(annotation(AnnotationKind.STAMP)), page = 3).single()
        assertThat(decoded.kind).isEqualTo(AnnotationKind.STAMP)
        assertThat(decoded.rect).isEqualTo(PdfRect(10f, 20f, 110f, 70f))
        assertThat(decoded.image).isNull()
    }

    @Test
    fun an_opacity_written_is_the_opacity_read_back() {
        val decoded = PdfAnnotationCodec.decode(rawOf(annotation(AnnotationKind.RECTANGLE, opacity = 0.25f)), page = 0).single()
        assertThat(decoded.opacity).isWithin(1e-6f).of(0.25f)
    }
}
