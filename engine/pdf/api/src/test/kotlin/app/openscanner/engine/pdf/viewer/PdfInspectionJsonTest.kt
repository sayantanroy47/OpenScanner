// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfInspectionJsonTest {
    private fun inspection(
        title: String = "Quarterly",
        fonts: List<PdfFont> = emptyList(),
        conformance: PdfConformance = PdfConformance(pdfA = 0, pdfUa = 0),
        active: PdfActiveContent = PdfActiveContent(0, false, 0, 0, 0, 0, 0, false),
    ) = PdfInspection(
        version = "PDF 1.7",
        encryption = "None",
        producer = "Ghostscript",
        creator = "Writer",
        title = title,
        author = "A. Person",
        subject = "",
        keywords = "",
        creationDate = "D:20260101",
        modDate = "",
        conformance = conformance,
        permissions = PdfPermissions.ALL,
        objectCount = 42,
        fonts = fonts,
        imageCount = 3,
        embeddedFileCount = 1,
        formFieldCount = 0,
        activeContent = active,
    )

    @Test
    fun the_export_is_an_object_with_every_section() {
        val json = PdfInspectionJson.write(inspection(), fileName = "report.pdf")

        assertThat(json).startsWith("{")
        assertThat(json.trim()).endsWith("}")
        val keys = listOf("file", "version", "encryption", "metadata", "conformance", "permissions", "objects", "fonts", "activeContent")
        for (key in keys) {
            assertThat(json).contains("\"$key\"")
        }
    }

    @Test
    fun the_file_name_is_left_out_when_none_is_given() {
        assertThat(PdfInspectionJson.write(inspection())).doesNotContain("\"file\"")
    }

    @Test
    fun quotes_backslashes_and_control_characters_are_escaped() {
        val json = PdfInspectionJson.write(inspection(title = "say \"hi\"\\there\n\u0001"))

        assertThat(json).contains("\"title\": \"say \\\"hi\\\"\\\\there\\n\\u0001\"")
    }

    @Test
    fun an_unset_conformance_claim_is_null_not_zero() {
        val json = PdfInspectionJson.write(inspection(conformance = PdfConformance(pdfA = 2, pdfUa = 0)))

        assertThat(json).contains("\"pdfA\": 2")
        assertThat(json).contains("\"pdfUa\": null")
    }

    @Test
    fun permissions_are_booleans() {
        val json = PdfInspectionJson.write(inspection())

        assertThat(json).contains("\"print\": true")
        assertThat(json).contains("\"fillForms\": true")
    }

    @Test
    fun each_font_is_an_object_in_the_fonts_array() {
        val json = PdfInspectionJson.write(
            inspection(fonts = listOf(PdfFont("Helvetica", "Type1", embedded = false), PdfFont("Arial", "TrueType", true))),
        )

        assertThat(json).contains("\"name\": \"Helvetica\"")
        assertThat(json).contains("\"embedded\": false")
        assertThat(json).contains("\"name\": \"Arial\"")
    }

    @Test
    fun an_empty_font_list_is_an_empty_array() {
        assertThat(PdfInspectionJson.write(inspection(fonts = emptyList()))).contains("\"fonts\": []")
    }

    @Test
    fun active_content_counts_are_written_as_numbers_and_flags() {
        val active = PdfActiveContent(
            javascript = 2,
            openActionScript = true,
            launch = 1,
            uri = 0,
            submit = 0,
            executableAttachments = 1,
            additionalActions = 4,
            hasForms = true,
        )
        val json = PdfInspectionJson.write(inspection(active = active))

        assertThat(json).contains("\"javascript\": 2")
        assertThat(json).contains("\"openActionScript\": true")
        assertThat(json).contains("\"executableAttachments\": 1")
        assertThat(json).contains("\"forms\": true")
    }

    @Test
    fun quote_wraps_plain_text_in_quotes() {
        assertThat(PdfInspectionJson.quote("plain")).isEqualTo("\"plain\"")
    }
}
