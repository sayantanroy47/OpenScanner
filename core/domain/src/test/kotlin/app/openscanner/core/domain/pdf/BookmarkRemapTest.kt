// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BookmarkRemapTest {
    private fun bookmark(title: String, page: Int, depth: Int = 0) = PdfBookmark(title, page, depth)

    @Test
    fun `bookmarks on kept pages follow their pages to the new positions`() {
        val bookmarks = listOf(bookmark("A", 0), bookmark("B", 2))

        val remapped = BookmarkRemap.remap(bookmarks, mapOf(2 to 0, 0 to 1))

        // The outline keeps its order (the list is a tree in reading order); each bookmark moves with its page.
        assertThat(remapped).containsExactly(bookmark("A", 1), bookmark("B", 0)).inOrder()
    }

    @Test
    fun `a bookmark on a removed page is dropped, and its children move up a level`() {
        val bookmarks = listOf(
            bookmark("Chapter", 0),
            bookmark("Section", 1, depth = 1),
            bookmark("Sub", 2, depth = 2),
        )

        val remapped = BookmarkRemap.remap(bookmarks, mapOf(1 to 0, 2 to 1))

        assertThat(remapped).containsExactly(bookmark("Section", 0, depth = 0), bookmark("Sub", 1, depth = 1)).inOrder()
    }

    @Test
    fun `a kept parent keeps its children one level below it`() {
        val bookmarks = listOf(
            bookmark("Chapter", 0),
            bookmark("Removed section", 1, depth = 1),
            bookmark("Kept subsection", 2, depth = 2),
            bookmark("Kept section", 3, depth = 1),
        )

        val remapped = BookmarkRemap.remap(bookmarks, mapOf(0 to 0, 2 to 1, 3 to 2))

        assertThat(remapped).containsExactly(
            bookmark("Chapter", 0, depth = 0),
            bookmark("Kept subsection", 1, depth = 1),
            bookmark("Kept section", 2, depth = 1),
        ).inOrder()
    }

    @Test
    fun `a bookmark that names no page of the file is dropped`() {
        val bookmarks = listOf(bookmark("Broken", -1), bookmark("Fine", 0))

        val remapped = BookmarkRemap.remap(bookmarks, mapOf(0 to 0))

        assertThat(remapped).containsExactly(bookmark("Fine", 0))
    }

    @Test
    fun `an empty outline stays empty`() {
        assertThat(BookmarkRemap.remap(emptyList(), mapOf(0 to 0))).isEmpty()
    }

    @Test
    fun `a depth that jumps by more than one still nests under the nearest bookmark above`() {
        val bookmarks = listOf(bookmark("Top", 0), bookmark("Deep", 1, depth = 3))

        val remapped = BookmarkRemap.remap(bookmarks, mapOf(0 to 0, 1 to 1))

        assertThat(remapped).containsExactly(bookmark("Top", 0, 0), bookmark("Deep", 1, 1)).inOrder()
    }

    @Test
    fun `shift moves pages and depths by the given offsets`() {
        val shifted = BookmarkRemap.shift(listOf(bookmark("A", 0), bookmark("B", 4, depth = 1)), pageOffset = 10, depthOffset = 1)

        assertThat(shifted).containsExactly(bookmark("A", 10, 1), bookmark("B", 14, 2)).inOrder()
    }

    @Test
    fun `shift leaves a bookmark that names no page as no page`() {
        val shifted = BookmarkRemap.shift(listOf(bookmark("Broken", -1)), pageOffset = 10, depthOffset = 0)

        assertThat(shifted.single().pageIndex).isEqualTo(-1)
    }
}
