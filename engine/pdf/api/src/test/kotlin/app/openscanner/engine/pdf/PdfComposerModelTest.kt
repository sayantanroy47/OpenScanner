// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfComposerModelTest {
    @Test
    fun composition_defaults_to_no_bookmarks_so_existing_callers_compile_and_write_none() {
        val composition = PdfComposition(
            destination = "/tmp/out.pdf",
            title = "t",
            sources = emptyList(),
            pieces = emptyList(),
            pages = emptyList(),
        )
        assertThat(composition.bookmarks).isEmpty()
    }

    @Test
    fun composition_carries_its_bookmarks_as_output_pages() {
        val bookmarks = listOf(PdfBookmark("Chapter 1", pageIndex = 0, depth = 0), PdfBookmark("Section", pageIndex = 3, depth = 1))
        val composition = PdfComposition(
            destination = "/tmp/out.pdf",
            title = "t",
            sources = emptyList(),
            pieces = emptyList(),
            pages = emptyList(),
            bookmarks = bookmarks,
        )
        assertThat(composition.bookmarks).containsExactlyElementsIn(bookmarks).inOrder()
    }
}
