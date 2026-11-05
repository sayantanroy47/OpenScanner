// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.PageRange
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The share sheet's rules for several documents (A10a-010) and for an open personal-numbers offer (A10a-012), as the state states them.
 * What the export makes from them is tested in core/domain (ExportCombinedTest).
 */
class ShareCombineStateTest {
    @Test
    fun two_documents_as_a_pdf_are_one_file_by_default() {
        val state = ShareUiState(documentCount = 2, format = ExportFormat.PDF)

        assertThat(state.combine).isTrue()
        assertThat(state.combined).isTrue()
    }

    @Test
    fun separate_files_or_another_format_is_not_one_combined_file() {
        assertThat(ShareUiState(documentCount = 2, format = ExportFormat.PDF, combine = false).combined).isFalse()
        assertThat(ShareUiState(documentCount = 2, format = ExportFormat.JPG).combined).isFalse()
        assertThat(ShareUiState(documentCount = 1, format = ExportFormat.PDF).combined).isFalse()
    }

    @Test
    fun a_share_of_several_documents_takes_every_page_and_no_range_applies() {
        val state = ShareUiState(documentCount = 2, pageCount = 5, range = PageRange.Single(0), rangeText = "9")

        assertThat(state.selectedCount).isEqualTo(5)
        assertThat(state.rangeOutside).isFalse()
    }

    @Test
    fun a_share_waits_for_the_answer_to_an_open_personal_numbers_offer() {
        val offered = ShareUiState(pageCount = 2, piiChecked = true, shareSafeOffered = true)
        val answered = offered.copy(shareSafeOffered = false)

        assertThat(offered.canExport).isFalse()
        assertThat(answered.canExport).isTrue()
    }
}
