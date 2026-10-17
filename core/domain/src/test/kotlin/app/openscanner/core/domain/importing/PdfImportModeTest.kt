// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfImportModeTest {
    @Test
    fun keeping_a_pdf_as_a_document_is_the_default() {
        assertThat(PdfImportMode.DEFAULT).isEqualTo(PdfImportMode.DOCUMENT)
        assertThat(ImportRequest(files = emptyList()).pdfs).isEqualTo(PdfImportMode.DOCUMENT)
    }

    @Test
    fun a_stored_name_reads_back_as_its_mode() {
        assertThat(PdfImportMode.fromName("SCAN")).isEqualTo(PdfImportMode.SCAN)
        assertThat(PdfImportMode.fromName("DOCUMENT")).isEqualTo(PdfImportMode.DOCUMENT)
    }

    @Test
    fun a_missing_or_unknown_name_reads_as_the_default() {
        assertThat(PdfImportMode.fromName(null)).isEqualTo(PdfImportMode.DOCUMENT)
        assertThat(PdfImportMode.fromName("FUTURE_MODE")).isEqualTo(PdfImportMode.DOCUMENT)
    }

    @Test
    fun every_mode_survives_the_round_trip_through_its_stored_name() {
        for (mode in PdfImportMode.entries) {
            assertThat(PdfImportMode.fromName(mode.name)).isEqualTo(mode)
        }
    }
}
