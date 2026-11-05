// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The verify screen names a page by its number, not by its file path inside the record (A8b). */
class VerifyProblemPageTest {
    @Test
    fun a_signed_page_file_reads_as_its_page_number() {
        assertThat(pageNumberOf("pages/page-003.jpg")).isEqualTo("3")
    }

    @Test
    fun an_added_page_reads_as_its_page_number() {
        assertThat(pageNumberOf("added/page-4.jpg")).isEqualTo("4")
    }

    @Test
    fun a_name_of_another_shape_is_kept_as_it_is() {
        assertThat(pageNumberOf("notes.txt")).isEqualTo("notes.txt")
    }
}
