// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageThumbnailCacheTest {
    private fun entry(name: String, bytes: Long, lastUsed: Long) = PageThumbnailCache.Entry(name, bytes, lastUsed)

    @Test
    fun `nothing is dropped while the pictures fit the budget`() {
        val pictures = listOf(entry("a", 40, 1), entry("b", 40, 2))

        assertThat(PageThumbnailCache.overBudget(pictures, budgetBytes = 80)).isEmpty()
    }

    @Test
    fun `the least recently used pictures go first, until what is left fits`() {
        val pictures = listOf(entry("new", 40, 30), entry("old", 40, 10), entry("middle", 40, 20))

        assertThat(PageThumbnailCache.overBudget(pictures, budgetBytes = 80)).containsExactly("old").inOrder()
        assertThat(PageThumbnailCache.overBudget(pictures, budgetBytes = 40)).containsExactly("old", "middle").inOrder()
    }

    @Test
    fun `a picture name carries the document, the file's time, the page and the width, and keeps to safe characters`() {
        val name = PageThumbnailCache.nameOf("ab-12/../c", fileTime = 99L, pageIndex = 3, widthPx = 240)

        assertThat(name).isEqualTo("ab-12c-99-3-240.jpg")
    }

    @Test
    fun `a saved file gets a new name, so its old pictures are not shown`() {
        assertThat(PageThumbnailCache.nameOf("doc", 1L, 0, 240)).isNotEqualTo(PageThumbnailCache.nameOf("doc", 2L, 0, 240))
    }

    @Test
    fun `a page's turn is the quarter turns between its rotation and its file's`() {
        assertThat(shownQuarterTurns(rotation = 0, fileRotation = 0)).isEqualTo(0)
        assertThat(shownQuarterTurns(rotation = 270, fileRotation = 90)).isEqualTo(2)
    }
}
