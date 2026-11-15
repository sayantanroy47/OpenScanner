// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.Assert.fail

class AnnotationExchangeTest {
    /** Page 0 is 800 points high and page 1 is 600, so a wrong height shows as a wrong place. */
    private val heights: PageHeights = { page -> if (page == 0) 800f else 600f }

    private fun annotation(
        id: Int,
        kind: AnnotationKind,
        page: Int = 0,
        rect: PdfRect = PdfRect(10f, 20f, 110f, 60f),
    ) = PdfAnnotation(id = id, page = page, kind = kind, rect = rect)

    /** One of every kind the exchange carries, with the fields each kind uses set to values that are exact in both formats. */
    private fun everyKind(): List<PdfAnnotation> = listOf(
        annotation(1, AnnotationKind.NOTE).copy(contents = "Look here", author = "Asha", color = PdfColor(1f, 1f, 0f)),
        annotation(2, AnnotationKind.FREE_TEXT, rect = PdfRect(50f, 100f, 300f, 140f)).copy(
            contents = "Check the total: 12.50 & tax < 2%",
            color = PdfColor(0f, 0f, 1f),
            fontSize = 14f,
            callout = listOf(PdfPoint(60f, 200f), PdfPoint(120f, 240f), PdfPoint(180f, 240f)),
        ),
        annotation(3, AnnotationKind.LINE, rect = PdfRect(100f, 100f, 200f, 150f)).copy(
            vertices = listOf(PdfPoint(100f, 100f), PdfPoint(200f, 150f)),
            lineStart = PdfLineEnding.SQUARE,
            lineEnding = PdfLineEnding.CLOSED_ARROW,
            borderWidth = 2f,
        ),
        annotation(4, AnnotationKind.RECTANGLE).copy(
            fill = PdfColor(0f, 0f, 1f),
            borderWidth = 1.5f,
            cloudy = true,
            color = PdfColor(128f / 255f, 0f, 1f),
            opacity = 0.5f,
        ),
        annotation(5, AnnotationKind.ELLIPSE, rect = PdfRect(200f, 300f, 260f, 340f)).copy(borderWidth = 1f, dashed = true),
        annotation(6, AnnotationKind.POLYGON, rect = PdfRect(10f, 10f, 50f, 50f)).copy(
            vertices = listOf(PdfPoint(10f, 10f), PdfPoint(50f, 10f), PdfPoint(30f, 50f)),
        ),
        annotation(7, AnnotationKind.POLYLINE, rect = PdfRect(10f, 10f, 50f, 50f)).copy(
            vertices = listOf(PdfPoint(10f, 10f), PdfPoint(30f, 50f), PdfPoint(50f, 20f)),
        ),
        annotation(8, AnnotationKind.HIGHLIGHT, rect = PdfRect(10f, 100f, 200f, 120f)).copy(
            quads = listOf(
                PdfQuad(PdfPoint(10f, 100f), PdfPoint(200f, 100f), PdfPoint(10f, 120f), PdfPoint(200f, 120f)),
            ),
            color = PdfColor(1f, 1f, 0f),
            opacity = 0.5f,
        ),
        annotation(9, AnnotationKind.UNDERLINE, rect = PdfRect(10f, 130f, 200f, 150f)).copy(
            quads = listOf(PdfQuad(PdfPoint(10f, 130f), PdfPoint(200f, 130f), PdfPoint(10f, 150f), PdfPoint(200f, 150f))),
        ),
        annotation(10, AnnotationKind.SQUIGGLY, rect = PdfRect(10f, 160f, 200f, 180f)).copy(
            quads = listOf(PdfQuad(PdfPoint(10f, 160f), PdfPoint(200f, 160f), PdfPoint(10f, 180f), PdfPoint(200f, 180f))),
        ),
        annotation(11, AnnotationKind.STRIKE_OUT, rect = PdfRect(10f, 190f, 200f, 210f)).copy(
            quads = listOf(PdfQuad(PdfPoint(10f, 190f), PdfPoint(200f, 190f), PdfPoint(10f, 210f), PdfPoint(200f, 210f))),
        ),
        annotation(12, AnnotationKind.INK, rect = PdfRect(10f, 10f, 40f, 40f)).copy(
            strokes = listOf(
                listOf(PdfPoint(10f, 10f), PdfPoint(20f, 30f)),
                listOf(PdfPoint(40f, 40f)),
            ),
            borderWidth = 2f,
        ),
        annotation(13, AnnotationKind.STAMP, rect = PdfRect(300f, 50f, 420f, 90f)).copy(stampName = "Approved"),
        annotation(14, AnnotationKind.NOTE, rect = PdfRect(10f, 300f, 30f, 320f)).copy(
            id = 14,
            inReplyTo = 1,
            author = "Ben",
            contents = "Agreed",
            status = ReviewStatus.ACCEPTED,
        ),
        annotation(15, AnnotationKind.LINK, rect = PdfRect(10f, 400f, 120f, 420f)).copy(
            linkUri = "https://example.com/a?b=1&c=<2>",
            linkPage = -1,
        ),
        annotation(16, AnnotationKind.LINK, rect = PdfRect(10f, 430f, 120f, 450f)).copy(linkPage = 2),
        annotation(17, AnnotationKind.FILE_ATTACHMENT, page = 1, rect = PdfRect(20f, 20f, 40f, 40f)).copy(
            contents = "Voice comment",
            author = "Asha",
            status = ReviewStatus.COMPLETED,
            inReplyTo = 14,
        ),
    )

    @Test
    fun xfdf_round_trips_every_kind_with_its_fields() {
        val written = everyKind()
        val text = XfdfCodec.write(written, heights)
        val read = XfdfCodec.read(text, heights)
        assertThat(read).isEqualTo(written)
    }

    @Test
    fun fdf_round_trips_every_kind_with_its_fields() {
        val written = everyKind()
        val bytes = FdfCodec.write(written, heights)
        val read = FdfCodec.read(bytes, heights)
        assertThat(read).isEqualTo(written)
    }

    @Test
    fun xfdf_writes_rectangles_in_pdf_user_space_with_the_page_height() {
        val text = XfdfCodec.write(listOf(annotation(1, AnnotationKind.RECTANGLE, rect = PdfRect(10f, 20f, 30f, 40f))), heights)
        // Top-left y 20 to 40 on an 800 point page is y 760 to 780 from the bottom.
        assertThat(text).contains("rect=\"10,760,30,780\"")
        assertThat(text).contains("<square ")
    }

    @Test
    fun fdf_writes_rectangles_in_pdf_user_space_with_the_page_height() {
        val bytes = FdfCodec.write(listOf(annotation(1, AnnotationKind.RECTANGLE, page = 1, rect = PdfRect(10f, 20f, 30f, 40f))), heights)
        val text = String(bytes, Charsets.ISO_8859_1)
        // Page 1 is 600 points high: y 20 to 40 becomes y 560 to 580.
        assertThat(text).contains("/Rect [10 560 30 580]")
        assertThat(text).contains("/Subtype /Square")
    }

    @Test
    fun a_reply_names_its_parent_and_the_status_is_the_review_state() {
        val text = XfdfCodec.write(everyKind(), heights)
        assertThat(text).contains("inreplyto=\"1\"")
        assertThat(text).contains("state=\"Accepted\"")
        assertThat(text).contains("statemodel=\"Review\"")
    }

    @Test
    fun every_line_ending_round_trips_at_either_end_in_both_formats() {
        for (ending in PdfLineEnding.entries) {
            val line = annotation(5, AnnotationKind.LINE).copy(
                vertices = listOf(PdfPoint(0f, 0f), PdfPoint(9f, 9f)),
                lineStart = ending,
                lineEnding = ending,
            )
            assertThat(XfdfCodec.read(XfdfCodec.write(listOf(line), heights), heights)).containsExactly(line)
            assertThat(FdfCodec.read(FdfCodec.write(listOf(line), heights), heights)).containsExactly(line)
        }
    }

    @Test
    fun a_cloud_and_a_callout_are_carried_by_both_formats() {
        val cloud = annotation(1, AnnotationKind.ELLIPSE).copy(cloudy = true)
        val callout = annotation(2, AnnotationKind.FREE_TEXT).copy(
            contents = "See",
            callout = listOf(PdfPoint(1f, 2f), PdfPoint(3f, 4f)),
        )
        val all = listOf(cloud, callout)
        assertThat(XfdfCodec.read(XfdfCodec.write(all, heights), heights)).isEqualTo(all)
        assertThat(FdfCodec.read(FdfCodec.write(all, heights), heights)).isEqualTo(all)
    }

    @Test
    fun a_dashed_border_of_every_kind_with_a_border_line_is_carried_by_both_formats() {
        val dashed = listOf(
            annotation(1, AnnotationKind.RECTANGLE).copy(dashed = true, cloudy = true),
            annotation(2, AnnotationKind.ELLIPSE).copy(dashed = true),
            annotation(3, AnnotationKind.POLYGON).copy(
                dashed = true,
                vertices = listOf(PdfPoint(10f, 20f), PdfPoint(110f, 20f), PdfPoint(60f, 60f)),
            ),
            annotation(4, AnnotationKind.POLYLINE).copy(
                dashed = true,
                vertices = listOf(PdfPoint(10f, 20f), PdfPoint(60f, 60f), PdfPoint(110f, 30f)),
            ),
            annotation(5, AnnotationKind.LINE).copy(dashed = true, vertices = listOf(PdfPoint(10f, 20f), PdfPoint(110f, 60f))),
            annotation(6, AnnotationKind.INK).copy(dashed = true, strokes = listOf(listOf(PdfPoint(10f, 20f), PdfPoint(30f, 40f)))),
        )
        assertThat(XfdfCodec.read(XfdfCodec.write(dashed, heights), heights)).isEqualTo(dashed)
        assertThat(FdfCodec.read(FdfCodec.write(dashed, heights), heights)).isEqualTo(dashed)
    }

    @Test
    fun a_dashed_border_is_the_dash_style_in_xfdf_and_the_d_border_style_in_fdf() {
        val shape = listOf(annotation(1, AnnotationKind.RECTANGLE).copy(borderWidth = 2f, dashed = true))
        val xfdf = XfdfCodec.write(shape, heights)
        assertThat(xfdf).contains("style=\"dash\"")
        assertThat(xfdf).contains("dashes=\"3,2\"")
        val fdf = String(FdfCodec.write(shape, heights), Charsets.ISO_8859_1)
        assertThat(fdf).contains("/BS << /W 2 /S /D /D [3 2] >>")
    }

    @Test
    fun a_solid_border_is_written_without_a_dash_style_and_reads_back_solid() {
        val shape = listOf(annotation(1, AnnotationKind.RECTANGLE).copy(borderWidth = 2f))
        val xfdf = XfdfCodec.write(shape, heights)
        assertThat(xfdf).doesNotContain("style=")
        assertThat(xfdf).doesNotContain("dashes=")
        val fdf = FdfCodec.write(shape, heights)
        assertThat(String(fdf, Charsets.ISO_8859_1)).contains("/BS << /W 2 >>")
        assertThat(XfdfCodec.read(xfdf, heights).single().dashed).isFalse()
        assertThat(FdfCodec.read(fdf, heights).single().dashed).isFalse()
    }

    @Test
    fun dashes_on_a_kind_without_a_border_line_are_not_carried() {
        val note = listOf(annotation(1, AnnotationKind.NOTE).copy(contents = "Hi", dashed = true))
        val xfdf = XfdfCodec.write(note, heights)
        assertThat(xfdf).doesNotContain("style=\"dash\"")
        assertThat(XfdfCodec.read(xfdf, heights).single().dashed).isFalse()
        val fdf = FdfCodec.write(note, heights)
        assertThat(String(fdf, Charsets.ISO_8859_1)).doesNotContain("/S /D")
        assertThat(FdfCodec.read(fdf, heights).single().dashed).isFalse()
    }

    @Test
    fun a_dashed_border_from_another_tool_is_read_whatever_its_dash_array() {
        val fdf = (
            "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [ << /Subtype /Square /Rect [1 1 20 20] " +
                "/BS << /Type /Border /W 3 /S /D /D [4 1 2] >> >> ] >> >>\nendobj\ntrailer\n<< >>\n%%EOF\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val fromFdf = FdfCodec.read(fdf, heights).single()
        assertThat(fromFdf.dashed).isTrue()
        assertThat(fromFdf.borderWidth).isEqualTo(3f)

        val xfdf = "<?xml version=\"1.0\"?><xfdf xmlns=\"http://ns.adobe.com/xfdf/\"><annots>" +
            "<circle page=\"0\" rect=\"1,1,20,20\" width=\"3\" style=\"dash\" dashes=\"4,1\"/></annots></xfdf>"
        val fromXfdf = XfdfCodec.read(xfdf, heights).single()
        assertThat(fromXfdf.kind).isEqualTo(AnnotationKind.ELLIPSE)
        assertThat(fromXfdf.dashed).isTrue()
    }

    @Test
    fun the_colour_survives_both_formats_exactly_for_every_eighth_bit_value() {
        for (value in 0..255 step 5) {
            val color = PdfColor(value / 255f, (255 - value) / 255f, value / 255f)
            val a = annotation(1, AnnotationKind.RECTANGLE).copy(color = color)
            assertThat(XfdfCodec.read(XfdfCodec.write(listOf(a), heights), heights).single().color).isEqualTo(color)
            assertThat(FdfCodec.read(FdfCodec.write(listOf(a), heights), heights).single().color).isEqualTo(color)
        }
    }

    @Test
    fun text_with_markup_characters_and_non_ascii_round_trips() {
        val note = annotation(1, AnnotationKind.NOTE).copy(contents = "A & B < C > \"D\" 'E' é 日本 ✓\nsecond line")
        assertThat(XfdfCodec.read(XfdfCodec.write(listOf(note), heights), heights)).containsExactly(note)
        assertThat(FdfCodec.read(FdfCodec.write(listOf(note), heights), heights)).containsExactly(note)
    }

    @Test
    fun an_annotation_without_an_object_number_is_written_and_read_back_as_zero() {
        val fresh = annotation(0, AnnotationKind.NOTE).copy(contents = "new")
        val read = XfdfCodec.read(XfdfCodec.write(listOf(fresh), heights), heights).single()
        assertThat(read.id).isEqualTo(0)
        assertThat(read.contents).isEqualTo("new")
        val readFdf = FdfCodec.read(FdfCodec.write(listOf(fresh), heights), heights).single()
        assertThat(readFdf.id).isEqualTo(0)
    }

    @Test
    fun a_fdf_with_an_indirect_annotation_object_is_read() {
        val fdf = (
            "%FDF-1.2\n" +
                "1 0 obj\n<< /FDF << /Annots [ 7 0 R ] >> >>\nendobj\n" +
                "7 0 obj\n<< /Type /Annot /Subtype /Highlight /Rect [10 700 200 720] /C [1 1 0] /CA 0.5 " +
                "/QuadPoints [10 720 200 720 10 700 200 700] /T (Ruth) /Contents (Nice) /NM (42) >>\nendobj\n" +
                "trailer\n<< /Root 1 0 R >>\n%%EOF\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val read = FdfCodec.read(fdf, heights).single()
        assertThat(read.kind).isEqualTo(AnnotationKind.HIGHLIGHT)
        assertThat(read.id).isEqualTo(42)
        assertThat(read.author).isEqualTo("Ruth")
        assertThat(read.contents).isEqualTo("Nice")
        assertThat(read.opacity).isEqualTo(0.5f)
        assertThat(read.rect).isEqualTo(PdfRect(10f, 80f, 200f, 100f))
        assertThat(read.quads).hasSize(1)
        assertThat(read.quads.single().upperLeft).isEqualTo(PdfPoint(10f, 80f))
    }

    @Test
    fun a_fdf_with_hexadecimal_and_escaped_strings_and_names_is_read() {
        val fdf = (
            "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [ << /Subtype /Text /Rect [1 1 2 2] " +
                "/Contents <FEFF00480069> /T (Pat \\(Lee\\)) /State /Rejected /StateModel /Review >> ] >> >>\nendobj\n" +
                "trailer\n<< >>\n%%EOF\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val read = FdfCodec.read(fdf, heights).single()
        assertThat(read.contents).isEqualTo("Hi")
        assertThat(read.author).isEqualTo("Pat (Lee)")
        assertThat(read.status).isEqualTo(ReviewStatus.REJECTED)
    }

    @Test
    fun a_fdf_skips_a_subtype_the_app_does_not_write_and_keeps_the_rest() {
        val fdf = (
            "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [ << /Subtype /Caret /Rect [1 1 2 2] >> " +
                "<< /Subtype /Text /Rect [1 1 2 2] /Contents (kept) >> ] >> >>\nendobj\ntrailer\n<< >>\n%%EOF\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val read = FdfCodec.read(fdf, heights)
        assertThat(read).hasSize(1)
        assertThat(read.single().contents).isEqualTo("kept")
    }

    @Test
    fun an_fdf_without_annots_has_no_annotations() {
        val fdf = "%FDF-1.2\n1 0 obj\n<< /FDF << >> >>\nendobj\ntrailer\n<< >>\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
        assertThat(FdfCodec.read(fdf, heights)).isEmpty()
    }

    @Test
    fun an_fdf_that_is_not_one_is_refused() {
        try {
            FdfCodec.read("not a form".toByteArray(), heights)
            fail("A file without the FDF header is refused")
        } catch (expected: AnnotationExchangeException) {
            assertThat(expected).hasMessageThat().contains("not an FDF")
        }
    }

    @Test
    fun an_fdf_with_an_unclosed_dictionary_is_refused() {
        val broken = "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [ << /Subtype /Text ".toByteArray(Charsets.ISO_8859_1)
        try {
            FdfCodec.read(broken, heights)
            fail("A broken FDF is refused rather than read in part")
        } catch (expected: AnnotationExchangeException) {
            assertThat(expected).isNotNull()
        }
    }

    @Test
    fun xfdf_that_is_not_xml_is_refused() {
        try {
            XfdfCodec.read("<xfdf><annots>", heights)
            fail("Broken XML is refused")
        } catch (expected: AnnotationExchangeException) {
            assertThat(expected).hasMessageThat().contains("not well formed")
        }
    }

    @Test
    fun xfdf_without_an_annots_element_is_refused() {
        try {
            XfdfCodec.read("<xfdf xmlns=\"http://ns.adobe.com/xfdf/\"><fields/></xfdf>", heights)
            fail("An XFDF with no annots is refused")
        } catch (expected: AnnotationExchangeException) {
            assertThat(expected).hasMessageThat().contains("no annots")
        }
    }

    @Test
    fun an_xfdf_from_another_tool_with_unknown_elements_is_read() {
        val xfdf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xfdf xmlns="http://ns.adobe.com/xfdf/" xml:space="preserve">
              <annots>
                <square page="0" name="9" rect="10,700,50,740" color="#FF0000" width="2" title="Sam">
                  <contents>Box it</contents>
                </square>
                <unknown-thing page="0"/>
                <text page="0" rect="0,0,20,20" color="#00FF00" name="10" inreplyto="9" state="Completed" statemodel="Review"/>
              </annots>
              <f href="source.pdf"/>
            </xfdf>
        """.trimIndent()
        val read = XfdfCodec.read(xfdf, heights)
        assertThat(read.map { it.kind }).containsExactly(AnnotationKind.RECTANGLE, AnnotationKind.NOTE).inOrder()
        assertThat(read[0].color).isEqualTo(PdfColor(1f, 0f, 0f))
        assertThat(read[0].rect).isEqualTo(PdfRect(10f, 60f, 50f, 100f))
        assertThat(read[0].author).isEqualTo("Sam")
        assertThat(read[1].inReplyTo).isEqualTo(9)
        assertThat(read[1].status).isEqualTo(ReviewStatus.COMPLETED)
    }

    @Test
    fun a_number_too_small_for_fixed_point_survives_the_exchange() {
        val tiny = annotation(1, AnnotationKind.NOTE).copy(opacity = 0.0001f, borderWidth = 0.5f)
        assertThat(FdfCodec.read(FdfCodec.write(listOf(tiny), heights), heights)).containsExactly(tiny)
        assertThat(XfdfCodec.read(XfdfCodec.write(listOf(tiny), heights), heights)).containsExactly(tiny)
    }

    @Test
    fun a_file_attachment_keeps_its_audio_name_and_type_in_xfdf_and_fdf() {
        val voice = annotation(3, AnnotationKind.FILE_ATTACHMENT).copy(
            attachment = PdfAttachment("voice.m4a", "audio/mp4", byteArrayOf(1, 2, 3)),
            contents = "Please revise",
        )
        for (back in listOf(
            XfdfCodec.read(XfdfCodec.write(listOf(voice), heights), heights).single(),
            FdfCodec.read(FdfCodec.write(listOf(voice), heights), heights).single(),
        )) {
            assertThat(back.attachment?.name).isEqualTo("voice.m4a")
            assertThat(back.attachment?.mimeType).isEqualTo("audio/mp4")
            assertThat(back.attachment?.bytes?.toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
            assertThat(back.contents).isEqualTo("Please revise")
            assertThat(back.rect).isEqualTo(voice.rect)
        }
    }

    @Test
    fun a_stamp_picture_is_carried_by_xfdf_and_fdf() {
        val stamp = annotation(13, AnnotationKind.STAMP, rect = PdfRect(300f, 50f, 420f, 90f)).copy(
            stampName = "Approved",
            image = PdfImage(byteArrayOf(-1, -40, -1, -39, 7), 1.5f),
        )
        for (back in listOf(
            XfdfCodec.read(XfdfCodec.write(listOf(stamp), heights), heights).single(),
            FdfCodec.read(FdfCodec.write(listOf(stamp), heights), heights).single(),
        )) {
            assertThat(back.image?.jpeg?.toList()).isEqualTo(stamp.image?.jpeg?.toList())
            assertThat(back.image?.aspect).isEqualTo(1.5f)
            assertThat(back.stampName).isEqualTo("Approved")
        }
    }

    @Test
    fun a_picture_or_audio_that_is_not_base64_is_dropped_and_the_annotation_is_kept() {
        val xfdf = "<?xml version=\"1.0\"?><xfdf xmlns=\"http://ns.adobe.com/xfdf/\"><annots>" +
            "<stamp page=\"0\" rect=\"1,1,20,20\" icon=\"Approved\"><image aspect=\"x\">!!!</image>" +
            "<embedded-file>%%%</embedded-file></stamp></annots></xfdf>"
        val read = XfdfCodec.read(xfdf, heights).single()
        assertThat(read.kind).isEqualTo(AnnotationKind.STAMP)
        assertThat(read.stampName).isEqualTo("Approved")
        assertThat(read.image).isNull()
        assertThat(read.attachment).isNull()
    }

    @Test
    fun xfdf_survives_control_characters_and_line_breaks_in_attributes_and_text() {
        val note = annotation(1, AnnotationKind.NOTE).copy(
            author = "Asha\u000C\tRao\nJr",
            linkUri = "https://x.test/a\nb",
            contents = "page\u0001 two",
        )
        val read = XfdfCodec.read(XfdfCodec.write(listOf(note), heights), heights).single()
        assertThat(read.author).isEqualTo("Asha\tRao\nJr")
        assertThat(read.linkUri).isEqualTo("https://x.test/a\nb")
        assertThat(read.contents).isEqualTo("page two")
    }

    @Test
    fun xfdf_with_a_byte_order_mark_is_read() {
        val written = XfdfCodec.write(listOf(annotation(1, AnnotationKind.NOTE).copy(contents = "hi")), heights)
        assertThat(XfdfCodec.read("\uFEFF" + written, heights).single().contents).isEqualTo("hi")
    }

    @Test
    fun fdf_resolves_many_indirect_annotations_by_their_object_number() {
        val count = 2_000
        val refs = (1..count).joinToString(" ") { "${it + 1} 0 R" }
        val objects = (1..count).joinToString("") { n ->
            "${n + 1} 0 obj\n<< /Subtype /Text /Rect [1 1 2 2] /Contents ($n) /NM ($n) >>\nendobj\n"
        }
        val fdf = "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [ $refs ] >> >>\nendobj\n$objects%%EOF\n"
            .toByteArray(Charsets.ISO_8859_1)
        val read = FdfCodec.read(fdf, heights)
        assertThat(read.map { it.id }).isEqualTo((1..count).toList())
        assertThat(read.map { it.contents }).isEqualTo((1..count).map { it.toString() })
    }

    @Test
    fun an_empty_list_round_trips_in_both_formats() {
        assertThat(XfdfCodec.read(XfdfCodec.write(emptyList(), heights), heights)).isEmpty()
        assertThat(FdfCodec.read(FdfCodec.write(emptyList(), heights), heights)).isEmpty()
    }

    @Test
    fun a_link_to_a_uri_and_a_link_to_a_page_are_both_kept() {
        val uri = annotation(20, AnnotationKind.LINK).copy(linkUri = "https://openscanner.app/x?y=%20")
        val page = annotation(21, AnnotationKind.LINK).copy(linkPage = 0)
        val all = listOf(uri, page)
        assertThat(FdfCodec.read(FdfCodec.write(all, heights), heights)).isEqualTo(all)
        assertThat(XfdfCodec.read(XfdfCodec.write(all, heights), heights)).isEqualTo(all)
    }

    @Test
    fun an_fdf_nested_thousands_deep_is_refused_rather_than_overflowing_the_stack() {
        val deep = "%FDF-1.2 1 0 obj << /FDF << /Annots " + "[".repeat(50_000) + "]".repeat(50_000) + " >> >> endobj"
        try {
            FdfCodec.read(deep.toByteArray(Charsets.ISO_8859_1), heights)
            fail("a file nested that deep must be refused")
        } catch (refused: AnnotationExchangeException) {
            assertThat(refused.message).contains("nests deeper")
        }
    }
}
