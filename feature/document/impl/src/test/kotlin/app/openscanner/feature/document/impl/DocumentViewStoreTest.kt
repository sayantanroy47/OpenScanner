// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.datastore.document.DocumentViewSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The remembered view of the document screen (R.8, D9): the layout is kept under a name, an unknown name falls back to the pages,
 * and every layout survives being saved and read back.
 */
class DocumentViewStoreTest {
    @Test
    fun the_default_setting_opens_on_the_pages() {
        assertThat(DocumentLayout.fromSetting(DocumentViewSettings.Default.layout)).isEqualTo(DocumentLayout.PAGES)
    }

    @Test
    fun the_grid_is_kept_under_its_grid_name() {
        assertThat(DocumentLayout.GRID.toSetting()).isEqualTo(DocumentViewSettings.LAYOUT_GRID)
        assertThat(DocumentLayout.fromSetting(DocumentViewSettings.LAYOUT_GRID)).isEqualTo(DocumentLayout.GRID)
    }

    @Test
    fun the_pages_are_kept_under_their_pages_name() {
        assertThat(DocumentLayout.PAGES.toSetting()).isEqualTo(DocumentViewSettings.LAYOUT_PAGES)
        assertThat(DocumentLayout.fromSetting(DocumentViewSettings.LAYOUT_PAGES)).isEqualTo(DocumentLayout.PAGES)
    }

    @Test
    fun an_unknown_name_from_a_newer_build_falls_back_to_the_pages() {
        assertThat(DocumentLayout.fromSetting("carousel")).isEqualTo(DocumentLayout.PAGES)
        assertThat(DocumentLayout.fromSetting("")).isEqualTo(DocumentLayout.PAGES)
    }

    @Test
    fun every_layout_survives_a_save_and_a_read_back() {
        DocumentLayout.entries.forEach { layout ->
            assertThat(DocumentLayout.fromSetting(layout.toSetting())).isEqualTo(layout)
        }
    }
}
