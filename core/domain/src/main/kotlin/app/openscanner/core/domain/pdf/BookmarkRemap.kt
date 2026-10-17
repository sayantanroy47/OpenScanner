// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark

/**
 * Moves bookmarks along with the pages they open (FR-PDF-002, FR-PDF-003, FR-PDF-001).
 *
 * A bookmark list is flat and in outline order, with depths; this object reads it as the tree it describes, changes the
 * tree, and writes it back in the same order. A bookmark whose page leaves the output is dropped, and its children move up
 * one level, so a chapter's sections survive when the chapter's first page is removed.
 */
object BookmarkRemap {
    /**
     * Keeps the bookmarks whose page is in [newIndexOf] and renumbers them to their new pages. Bookmarks on other pages, and
     * bookmarks that name no page (-1), are dropped and their children are promoted.
     */
    fun remap(bookmarks: List<PdfBookmark>, newIndexOf: Map<Int, Int>): List<PdfBookmark> {
        val out = ArrayList<PdfBookmark>(bookmarks.size)
        collect(toTree(bookmarks), newIndexOf, 0, out)
        return out
    }

    /**
     * The same bookmarks with every page moved by [pageOffset] and every depth by [depthOffset]: how a file's bookmarks join a
     * merged one. A bookmark that names no page (-1) keeps naming none, rather than pointing at a page it never meant.
     */
    fun shift(bookmarks: List<PdfBookmark>, pageOffset: Int, depthOffset: Int): List<PdfBookmark> =
        bookmarks.map { bookmark ->
            val page = if (bookmark.pageIndex < 0) NO_PAGE else bookmark.pageIndex + pageOffset
            PdfBookmark(bookmark.title, page, bookmark.depth + depthOffset)
        }

    private const val NO_PAGE = -1

    private class Node(val title: String, val page: Int) {
        val children = ArrayList<Node>()
    }

    /** Builds the tree from the flat, pre-order list: each bookmark is a child of the nearest earlier one with a smaller depth. */
    private fun toTree(flat: List<PdfBookmark>): List<Node> {
        val roots = ArrayList<Node>()
        val open = ArrayList<Pair<Int, Node>>()
        for (bookmark in flat) {
            val depth = bookmark.depth.coerceAtLeast(0)
            while (open.isNotEmpty() && open.last().first >= depth) open.removeAt(open.lastIndex)
            val node = Node(bookmark.title, bookmark.pageIndex)
            if (open.isEmpty()) roots += node else open.last().second.children += node
            open += depth to node
        }
        return roots
    }

    private fun collect(nodes: List<Node>, newIndexOf: Map<Int, Int>, depth: Int, out: MutableList<PdfBookmark>) {
        for (node in nodes) {
            val target = newIndexOf[node.page]
            if (target != null) {
                out += PdfBookmark(node.title, target, depth)
                collect(node.children, newIndexOf, depth + 1, out)
            } else {
                collect(node.children, newIndexOf, depth, out)
            }
        }
    }
}
