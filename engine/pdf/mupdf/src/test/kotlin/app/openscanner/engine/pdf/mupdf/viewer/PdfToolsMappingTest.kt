// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfFont
import app.openscanner.engine.pdf.viewer.PdfLayer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfToolsMappingTest {
    @Test
    fun layers_are_read_as_name_and_visibility_pairs_with_their_index() {
        val raw = arrayOf<Any?>("Notes", true, "Watermark", false)

        assertThat(PdfToolsMapping.layers(raw)).containsExactly(
            PdfLayer(0, "Notes", true),
            PdfLayer(1, "Watermark", false),
        ).inOrder()
    }

    @Test
    fun a_layer_with_a_damaged_pair_is_dropped_but_keeps_the_index_of_the_others() {
        val raw = arrayOf<Any?>("Good", true, 7, true, "Also good", false)

        val layers = PdfToolsMapping.layers(raw)

        assertThat(layers).containsExactly(PdfLayer(0, "Good", true), PdfLayer(2, "Also good", false)).inOrder()
    }

    @Test
    fun an_odd_length_layer_array_keeps_only_whole_pairs() {
        assertThat(PdfToolsMapping.layers(arrayOf<Any?>("Only", true, "Dangling"))).hasSize(1)
    }

    @Test
    fun an_attachment_size_of_minus_one_is_unknown_and_a_blank_name_gets_a_number() {
        val raw = arrayOf<Any?>("a.pdf", "application/pdf", 120, "", "application/octet-stream", -1)

        val files = PdfToolsMapping.attachments(raw)

        assertThat(files[0]).isEqualTo(PdfAttachment(0, "a.pdf", "application/pdf", 120L))
        assertThat(files[1].name).isEqualTo("attachment-2")
        assertThat(files[1].size).isNull()
    }

    @Test
    fun attachments_with_a_wrong_type_are_dropped() {
        val raw = arrayOf<Any?>("ok.txt", "text/plain", 3, null, "text/plain", 3)

        assertThat(PdfToolsMapping.attachments(raw).map { it.name }).containsExactly("ok.txt")
    }

    @Test
    fun fonts_are_read_as_name_subtype_and_embedding() {
        val raw = arrayOf<Any?>("Helvetica", "Type1", false, "Arial", "TrueType", true)

        assertThat(PdfToolsMapping.fonts(raw)).containsExactly(
            PdfFont("Helvetica", "Type1", false),
            PdfFont("Arial", "TrueType", true),
        ).inOrder()
    }

    @Test
    fun a_font_with_no_name_is_called_unnamed() {
        assertThat(PdfToolsMapping.fonts(arrayOf<Any?>("", "Type3", true)).single().name).isEqualTo("(unnamed)")
    }

    @Test
    fun equal_fonts_are_listed_once() {
        val fonts = PdfToolsMapping.fonts(arrayOf<Any?>("Arial", "TrueType", true, "Arial", "TrueType", true, "Arial", "TrueType", false))

        assertThat(PdfToolsMapping.distinctFonts(fonts)).hasSize(2)
    }

    @Test
    fun the_inspection_is_built_from_its_key_value_pairs() {
        val raw = arrayOf<Any?>(
            "version", "PDF 1.7",
            "encryption", "None",
            "producer", "  Ghostscript  ",
            "title", "Quarterly",
            "pdfA", 2,
            "pdfUa", 0,
            "canPrint", true,
            "canCopy", false,
            "canEdit", false,
            "canAnnotate", true,
            "canFillForms", true,
            "canAssemble", false,
            "objectCount", 30,
            "fontCount", 4,
            "imageCount", 2,
            "embeddedFileCount", 1,
            "formFieldCount", 0,
            "hasAcroForm", false,
            "hasOpenAction", true,
            "openActionScript", false,
            "javascriptCount", 1,
            "launchCount", 0,
            "uriCount", 5,
            "submitCount", 0,
            "additionalActionCount", 2,
        )
        val attachments = listOf(PdfAttachment(0, "tool.exe", "application/octet-stream", 9L))

        val inspection = PdfToolsMapping.inspection(raw, fonts = emptyList(), attachments = attachments)

        assertThat(inspection.version).isEqualTo("PDF 1.7")
        assertThat(inspection.producer).isEqualTo("Ghostscript")
        assertThat(inspection.title).isEqualTo("Quarterly")
        assertThat(inspection.conformance.pdfA).isEqualTo(2)
        assertThat(inspection.conformance.pdfUa).isEqualTo(0)
        assertThat(inspection.permissions.print).isTrue()
        assertThat(inspection.permissions.copy).isFalse()
        assertThat(inspection.permissions.fillForms).isTrue()
        assertThat(inspection.activeContent.javascript).isEqualTo(1)
        assertThat(inspection.activeContent.uri).isEqualTo(5)
        assertThat(inspection.activeContent.executableAttachments).isEqualTo(1)
        assertThat(inspection.activeContent.additionalActions).isEqualTo(2)
        assertThat(inspection.activeContent.hasAny).isTrue()
        assertThat(inspection.activeContent.runsCode).isTrue()
    }

    @Test
    fun a_missing_key_reads_as_its_empty_answer_not_a_crash() {
        val inspection = PdfToolsMapping.inspection(emptyArray(), fonts = emptyList(), attachments = emptyList())

        assertThat(inspection.version).isEmpty()
        assertThat(inspection.objectCount).isEqualTo(0)
        assertThat(inspection.permissions.print).isFalse()
        assertThat(inspection.activeContent.hasAny).isFalse()
        assertThat(inspection.conformance.pdfA).isEqualTo(0)
    }

    @Test
    fun a_wrongly_typed_value_reads_as_its_empty_answer() {
        val raw = arrayOf<Any?>("javascriptCount", "two", "canPrint", 1, "title", 5)

        val inspection = PdfToolsMapping.inspection(raw, emptyList(), emptyList())

        assertThat(inspection.activeContent.javascript).isEqualTo(0)
        assertThat(inspection.permissions.print).isFalse()
        assertThat(inspection.title).isEmpty()
    }

    @Test
    fun a_forms_flag_is_set_by_an_acroform_or_by_widgets() {
        val withWidgets = PdfToolsMapping.inspection(arrayOf<Any?>("formFieldCount", 3), emptyList(), emptyList())
        val withAcroForm = PdfToolsMapping.inspection(arrayOf<Any?>("hasAcroForm", true), emptyList(), emptyList())

        assertThat(withWidgets.activeContent.hasForms).isTrue()
        assertThat(withAcroForm.activeContent.hasForms).isTrue()
    }

    @Test
    fun a_page_usage_is_its_image_count_then_its_fonts() {
        val raw = arrayOf<Any?>(2, "Helvetica", "Type1", false, "Arial", "TrueType", true)

        val usage = PdfToolsMapping.pageUsage(3, raw)

        assertThat(usage.page).isEqualTo(3)
        assertThat(usage.images).isEqualTo(2)
        assertThat(usage.fonts).containsExactly(
            PdfFont("Helvetica", "Type1", false),
            PdfFont("Arial", "TrueType", true),
        ).inOrder()
    }

    @Test
    fun a_page_usage_with_no_image_count_has_none_and_keeps_its_fonts() {
        val usage = PdfToolsMapping.pageUsage(0, arrayOf<Any?>(null, "F", "Type1", true))

        assertThat(usage.images).isEqualTo(0)
        assertThat(usage.fonts.single().name).isEqualTo("F")
    }

    @Test
    fun a_page_usage_with_nothing_in_it_is_empty() {
        val usage = PdfToolsMapping.pageUsage(0, emptyArray())

        assertThat(usage.images).isEqualTo(0)
        assertThat(usage.fonts).isEmpty()
    }
}
