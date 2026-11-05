// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The work sheet names an import by its file, not only "Importing" (D3-031, DF1-016). */
class ImportShownNameTest {
    @Test
    fun one_file_is_shown_by_its_name_without_the_extension() {
        assertThat(ImportWorker.shownName(arrayOf("rental-form.pdf"))).isEqualTo("rental-form")
    }

    @Test
    fun several_files_are_shown_by_the_first_and_how_many_more() {
        assertThat(ImportWorker.shownName(arrayOf("a.jpg", "b.jpg", "c.jpg"))).isEqualTo("a +2")
    }

    @Test
    fun no_files_or_a_blank_name_shows_nothing() {
        assertThat(ImportWorker.shownName(emptyArray())).isNull()
        assertThat(ImportWorker.shownName(arrayOf(".pdf"))).isNull()
    }
}
