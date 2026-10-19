// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfBookmark
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PagePlanTest {
    private fun pages(vararg indexes: Int) = indexes.map { OutputPage(sourceIndex = it, rotation = 0) }

    @Test
    fun `a reordered list of existing pages is a valid edit`() {
        assertThat(PagePlan.isValid(pageCount = 3, pages = pages(2, 0, 1))).isTrue()
    }

    @Test
    fun `an edit that keeps no page is refused`() {
        assertThat(PagePlan.isValid(pageCount = 3, pages = emptyList())).isFalse()
    }

    @Test
    fun `a page listed twice is a valid result, a duplicate written as a second copy`() {
        assertThat(PagePlan.isValid(pageCount = 3, pages = pages(0, 0))).isTrue()
    }

    @Test
    fun `a duplicated page cannot be saved in place, because a page is one object in its file`() {
        assertThat(PagePlan.isInPlaceResult(pages(0, 0))).isFalse()
        assertThat(PagePlan.isInPlaceResult(pages(0, 1))).isTrue()
    }

    @Test
    fun `a blank page is a valid result but not an in-place one`() {
        val withBlank = listOf(OutputPage(0, 0), OutputPage(BLANK_PAGE_INDEX, 0))

        assertThat(PagePlan.isValid(pageCount = 1, pages = withBlank)).isTrue()
        assertThat(PagePlan.isInPlaceResult(withBlank)).isFalse()
    }

    @Test
    fun `a page inserted from another document is valid but not in place`() {
        val inserted = listOf(OutputPage(0, 0), OutputPage(0, 0, document = DocumentId("other")))

        assertThat(PagePlan.isValid(pageCount = 1, pages = inserted)).isTrue()
        assertThat(PagePlan.isInPlaceResult(inserted)).isFalse()
    }

    @Test
    fun `an own page index past the end is still refused even when other pages are blank`() {
        val pages = listOf(OutputPage(BLANK_PAGE_INDEX, 0), OutputPage(4, 0))

        assertThat(PagePlan.isValid(pageCount = 2, pages = pages)).isFalse()
    }

    @Test
    fun `own positions take the first place of each own page, for bookmarks`() {
        val pages = listOf(
            OutputPage(2, 0),
            OutputPage(BLANK_PAGE_INDEX, 0),
            OutputPage(0, 0),
            OutputPage(2, 0),
            OutputPage(0, 0, document = DocumentId("other")),
        )

        assertThat(PagePlan.ownPositions(pages)).isEqualTo(mapOf(2 to 0, 0 to 2))
    }

    @Test
    fun `removed counts only the document's own pages`() {
        val pages = listOf(OutputPage(1, 0), OutputPage(BLANK_PAGE_INDEX, 0), OutputPage(0, 0, document = DocumentId("other")))

        assertThat(PagePlan.removed(pageCount = 3, pages = pages)).containsExactly(0, 2)
    }

    @Test
    fun `a page index outside the file is refused`() {
        assertThat(PagePlan.isValid(pageCount = 3, pages = pages(3))).isFalse()
        // -1 is the blank page, which is a place in the order rather than a page of the file, so the first index below it is used.
        assertThat(PagePlan.isValid(pageCount = 3, pages = pages(-2))).isFalse()
    }

    @Test
    fun `a rotation that is not a quarter turn is refused`() {
        assertThat(PagePlan.isValid(3, listOf(OutputPage(0, rotation = 45)))).isFalse()
        assertThat(PagePlan.isValid(3, listOf(OutputPage(0, rotation = 360)))).isFalse()
    }

    @Test
    fun `every quarter turn is a valid rotation`() {
        for (rotation in listOf(0, 90, 180, 270)) {
            assertThat(PagePlan.isValid(1, listOf(OutputPage(0, rotation)))).isTrue()
        }
    }

    @Test
    fun `removed is the pages the edit leaves out`() {
        assertThat(PagePlan.removed(pageCount = 5, pages = pages(4, 1))).containsExactly(0, 2, 3)
    }

    @Test
    fun `nothing is removed when every page is kept, in any order`() {
        assertThat(PagePlan.removed(pageCount = 3, pages = pages(1, 2, 0))).isEmpty()
    }

    @Test
    fun `an edit that only moves or rotates can be saved incrementally`() {
        val bookmarks = listOf(PdfBookmark("Chapter", pageIndex = 0, depth = 0))

        assertThat(PagePlan.canSaveIncrementally(removed = emptySet(), bookmarks = bookmarks)).isTrue()
    }

    @Test
    fun `an edit that removes a page a bookmark opens cannot be saved incrementally`() {
        val bookmarks = listOf(PdfBookmark("Chapter", pageIndex = 2, depth = 0))

        assertThat(PagePlan.canSaveIncrementally(removed = setOf(2), bookmarks = bookmarks)).isFalse()
    }

    @Test
    fun `removing a page no bookmark opens keeps the edit incremental`() {
        val bookmarks = listOf(PdfBookmark("Chapter", pageIndex = 0, depth = 0))

        assertThat(PagePlan.canSaveIncrementally(removed = setOf(1), bookmarks = bookmarks)).isTrue()
    }

    @Test
    fun `newIndexOf maps each kept page to its position in the edit`() {
        val mapping = PagePlan.newIndexOf(pages(3, 0, 2))

        assertThat(mapping).isEqualTo(mapOf(3 to 0, 0 to 1, 2 to 2))
    }

    @Test
    fun `turning a page wraps around the four quarter turns, in both directions`() {
        assertThat(PageRotation.turn(0, 1)).isEqualTo(90)
        assertThat(PageRotation.turn(270, 1)).isEqualTo(0)
        assertThat(PageRotation.turn(0, -1)).isEqualTo(270)
        assertThat(PageRotation.turn(0, 4)).isEqualTo(0)
        assertThat(PageRotation.turn(90, 2)).isEqualTo(270)
    }
}
