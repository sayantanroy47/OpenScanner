// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The Details tab's plain words: what a document is, how it came in, and what is left out when it is not known (R.8, D2). */
class DocumentWordsTest {
    @Test
    fun every_capture_but_an_import_is_said_to_be_taken_with_the_camera() {
        SourceMode.entries.filter { it != SourceMode.IMPORT }.forEach { mode ->
            assertThat(DocumentWords.howScannedRes(mode))
                .isEqualTo(R.string.os_feature_document_impl_details_scanned_camera)
        }
    }

    @Test
    fun an_imported_file_is_said_to_come_from_a_file() {
        assertThat(DocumentWords.howScannedRes(SourceMode.IMPORT))
            .isEqualTo(R.string.os_feature_document_impl_details_scanned_file)
    }

    @Test
    fun every_document_type_has_a_name_of_its_own() {
        val names = DocumentType.entries.map { DocumentWords.typeLabelRes(it) }
        assertThat(names.distinct()).hasSize(DocumentType.entries.size)
    }

    @Test
    fun every_source_mode_has_a_name() {
        val names = SourceMode.entries.map { DocumentWords.sourceLabelRes(it) }
        assertThat(names.distinct()).hasSize(SourceMode.entries.size)
    }

    @Test
    fun every_colour_label_has_a_name_of_its_own() {
        val names = DocumentColor.entries.map { DocumentWords.colourLabelRes(it) }
        assertThat(names.distinct()).hasSize(DocumentColor.entries.size)
    }

    @Test
    fun a_size_that_is_not_known_is_left_out_rather_than_shown_as_nothing() {
        assertThat(DocumentWords.knownSizeOrNull(0L)).isNull()
        assertThat(DocumentWords.knownSizeOrNull(-1L)).isNull()
    }

    @Test
    fun a_known_size_is_kept_as_it_is() {
        assertThat(DocumentWords.knownSizeOrNull(1_400_000L)).isEqualTo(1_400_000L)
    }

    @Test
    fun no_issuer_row_is_made_when_nothing_was_read() {
        assertThat(DocumentWords.issuerOrNull(emptyList())).isNull()
    }

    @Test
    fun a_found_value_is_very_likely_from_ninety_per_cent_and_likely_below() {
        assertThat(DocumentWords.judgementRes(0.9f)).isEqualTo(R.string.os_feature_document_impl_very_likely)
        assertThat(DocumentWords.judgementRes(0.89f)).isEqualTo(R.string.os_feature_document_impl_likely)
    }
}
