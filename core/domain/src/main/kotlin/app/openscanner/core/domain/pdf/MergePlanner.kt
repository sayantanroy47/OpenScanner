// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage

/** One file to merge: its path and password, the pages of it to keep in order, and whether its bookmarks come along. */
data class MergeInput(
    val path: String,
    val password: String?,
    /** The title its bookmark carries when [MergePlanner.plan] writes one bookmark per file. */
    val title: String,
    val info: PdfInfo,
    val pages: List<Int>,
    val keepBookmarks: Boolean,
)

/** What a merge writes: the sources in order, and the outline of the output. */
data class MergePlan(
    val sources: List<PdfSource>,
    val bookmarks: List<PdfBookmark>,
    val pageCount: Int,
)

/**
 * Plans a merge of several PDFs into one (FR-PDF-002).
 *
 * The pages of each file follow in the order the files are listed, and the pages of a file follow the order its selection
 * was given. With [bookmarkEachFile], each file gets a top-level bookmark at its first page, named after the file, and its own
 * bookmarks sit one level below it, so the merged outline still shows where each document starts (the PRD's "optional
 * bookmark per merged file"). Without it, a file's bookmarks join the outline directly, when [MergeInput.keepBookmarks] is set.
 *
 * A file with no page selected contributes nothing and is left out of the output.
 */
object MergePlanner {
    fun plan(inputs: List<MergeInput>, bookmarkEachFile: Boolean): MergePlan {
        val sources = ArrayList<PdfSource>(inputs.size)
        val bookmarks = ArrayList<PdfBookmark>()
        var offset = 0
        for (input in inputs) {
            val pages = input.pages.filter { it in 0 until input.info.pageCount }.distinct()
            if (pages.isEmpty()) continue
            sources += PdfSource(
                path = input.path,
                password = input.password,
                pages = pages.map { PdfSourcePage(index = it, rotation = input.info.pages[it].rotation) },
            )
            val kept = if (input.keepBookmarks) {
                BookmarkRemap.remap(input.info.bookmarks, pages.withIndex().associate { (position, page) -> page to position })
            } else {
                emptyList()
            }
            if (bookmarkEachFile) {
                bookmarks += PdfBookmark(input.title, offset, 0)
                bookmarks += BookmarkRemap.shift(kept, offset, depthOffset = 1)
            } else {
                bookmarks += BookmarkRemap.shift(kept, offset, depthOffset = 0)
            }
            offset += pages.size
        }
        return MergePlan(sources = sources, bookmarks = bookmarks, pageCount = offset)
    }
}
