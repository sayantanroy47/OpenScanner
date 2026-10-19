// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfSourcePage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MergePlannerTest {
    private fun info(pages: Int, rotation: Int = 0, bookmarks: List<PdfBookmark> = emptyList()) = PdfInfo(
        pageCount = pages,
        pages = List(pages) { PdfPageInfo(612f, 792f, rotation) },
        bookmarks = bookmarks,
        encrypted = false,
        permissions = PdfPermissions.ALL,
    )

    private fun input(
        path: String,
        info: PdfInfo,
        pages: List<Int> = (0 until info.pageCount).toList(),
        keepBookmarks: Boolean = true,
        password: String? = null,
    ) = MergeInput(path, password, title = path.removeSuffix(".pdf"), info = info, pages = pages, keepBookmarks = keepBookmarks)

    @Test
    fun `pages follow the order the files are listed, each file's pages in their own order`() {
        val plan = MergePlanner.plan(
            listOf(
                input("a.pdf", info(2), pages = listOf(1, 0)),
                input("b.pdf", info(3)),
            ),
            bookmarkEachFile = false,
        )

        assertThat(plan.pageCount).isEqualTo(5)
        assertThat(plan.sources.map { it.path }).containsExactly("a.pdf", "b.pdf").inOrder()
        assertThat(plan.sources[0].pages.map { it.index }).containsExactly(1, 0).inOrder()
        assertThat(plan.sources[1].pages.map { it.index }).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun `each merged page keeps the rotation it already shows`() {
        val plan = MergePlanner.plan(listOf(input("a.pdf", info(1, rotation = 90))), bookmarkEachFile = false)

        assertThat(plan.sources.single().pages).containsExactly(PdfSourcePage(index = 0, rotation = 90))
    }

    @Test
    fun `a file with no page selected contributes nothing and is left out`() {
        val plan = MergePlanner.plan(
            listOf(input("a.pdf", info(2), pages = emptyList()), input("b.pdf", info(1))),
            bookmarkEachFile = false,
        )

        assertThat(plan.sources.map { it.path }).containsExactly("b.pdf")
        assertThat(plan.pageCount).isEqualTo(1)
    }

    @Test
    fun `page indexes past the end of a file are ignored and repeats are merged`() {
        val plan = MergePlanner.plan(
            listOf(input("a.pdf", info(2), pages = listOf(0, 0, 7, 1))),
            bookmarkEachFile = false,
        )

        assertThat(plan.sources.single().pages.map { it.index }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun `one bookmark per file opens at the file's first page and holds its own bookmarks one level down`() {
        val first = info(2, bookmarks = listOf(PdfBookmark("Intro", 0, 0), PdfBookmark("Detail", 1, 1)))
        val second = info(3, bookmarks = listOf(PdfBookmark("Part two", 2, 0)))

        val plan = MergePlanner.plan(
            listOf(input("a.pdf", first), input("b.pdf", second)),
            bookmarkEachFile = true,
        )

        assertThat(plan.bookmarks).containsExactly(
            PdfBookmark("a", 0, 0),
            PdfBookmark("Intro", 0, 1),
            PdfBookmark("Detail", 1, 2),
            PdfBookmark("b", 2, 0),
            PdfBookmark("Part two", 4, 1),
        ).inOrder()
    }

    @Test
    fun `without the per-file bookmark, the bookmarks of each file join the outline directly`() {
        val first = info(2, bookmarks = listOf(PdfBookmark("Intro", 0, 0)))
        val second = info(3, bookmarks = listOf(PdfBookmark("Part two", 1, 0)))

        val plan = MergePlanner.plan(
            listOf(input("a.pdf", first), input("b.pdf", second)),
            bookmarkEachFile = false,
        )

        assertThat(plan.bookmarks).containsExactly(PdfBookmark("Intro", 0, 0), PdfBookmark("Part two", 3, 0)).inOrder()
    }

    @Test
    fun `a file that does not keep its bookmarks adds none, though the per-file bookmark still opens it`() {
        val first = info(2, bookmarks = listOf(PdfBookmark("Intro", 0, 0)))

        val plan = MergePlanner.plan(
            listOf(input("a.pdf", first, keepBookmarks = false), input("b.pdf", info(1))),
            bookmarkEachFile = true,
        )

        assertThat(plan.bookmarks).containsExactly(PdfBookmark("a", 0, 0), PdfBookmark("b", 2, 0)).inOrder()
    }

    @Test
    fun `a bookmark on a page that is not merged is dropped with its page`() {
        val source = info(3, bookmarks = listOf(PdfBookmark("Kept", 0, 0), PdfBookmark("Left out", 2, 0)))

        val plan = MergePlanner.plan(
            listOf(input("a.pdf", source, pages = listOf(0, 1))),
            bookmarkEachFile = false,
        )

        assertThat(plan.bookmarks).containsExactly(PdfBookmark("Kept", 0, 0))
    }

    @Test
    fun `a bookmark's page is in the output's numbering, not the file's`() {
        val source = info(3, bookmarks = listOf(PdfBookmark("Third", 2, 0)))

        val plan = MergePlanner.plan(
            listOf(input("a.pdf", info(2)), input("b.pdf", source, pages = listOf(2, 0))),
            bookmarkEachFile = false,
        )

        assertThat(plan.bookmarks).containsExactly(PdfBookmark("Third", 2, 0))
    }

    @Test
    fun `nothing selected gives an empty plan`() {
        val plan = MergePlanner.plan(listOf(input("a.pdf", info(2), pages = emptyList())), bookmarkEachFile = true)

        assertThat(plan.pageCount).isEqualTo(0)
        assertThat(plan.sources).isEmpty()
        assertThat(plan.bookmarks).isEmpty()
    }
}
