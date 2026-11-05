// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The document-level "Searchable" rule (A8-013): every page read, not the page on screen. */
class DocumentSearchableTest {
    @Test
    fun `a document whose every page has a reading is searchable`() {
        assertThat(documentSearchable(unread = 0, pageCount = 3)).isTrue()
    }

    @Test
    fun `one unread page makes the whole document not searchable, so the chip does not change while paging`() {
        assertThat(documentSearchable(unread = 1, pageCount = 3)).isFalse()
    }

    @Test
    fun `before the count is known the document is not called searchable`() {
        assertThat(documentSearchable(unread = null, pageCount = 3)).isFalse()
    }

    @Test
    fun `an empty document is not searchable`() {
        assertThat(documentSearchable(unread = 0, pageCount = 0)).isFalse()
    }
}
