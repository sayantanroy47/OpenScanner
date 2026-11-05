// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A Word, Excel or PowerPoint file is recognised as an Office file and handed to an Office app, not converted here (A5-010). */
class ConvertOfficeKindTest {
    @Test
    fun the_office_formats_are_recognised_by_name_and_by_type() {
        assertThat(ConvertFileKind.of("report.docx", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("budget.XLSX", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("deck.pptx", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("download", ConvertFileKind.OFFICE_MIME_TYPES.first())).isEqualTo(ConvertFileKind.OFFICE)
    }

    @Test
    fun the_older_and_open_office_formats_and_rich_text_are_handed_on_too() {
        assertThat(ConvertFileKind.of("letter.doc", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("sums.xls", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("talk.odp", null)).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("note.rtf", "text/rtf")).isEqualTo(ConvertFileKind.OFFICE)
        assertThat(ConvertFileKind.of("download", "application/vnd.oasis.opendocument.text")).isEqualTo(ConvertFileKind.OFFICE)
    }

    @Test
    fun an_office_file_has_no_converter_of_its_own() {
        assertThat(ConvertFileKind.OFFICE.flow).isNull()
        assertThat(convertersFor(ConvertFileKind.OFFICE, "content://picked")).isEmpty()
    }
}
