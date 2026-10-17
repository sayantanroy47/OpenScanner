// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import java.util.TreeSet

/**
 * Which pages a stamp or an initial goes on (M4 4.1, FR-SIG-005). The person types the pages the way they count them, from 1: `all`,
 * or a list of pages and ranges such as `1-3, 5, 8-`.
 */
object PageSelection {
    private val ALL_WORDS = setOf("all", "*")

    /** Every page of a document of [pageCount] pages, in order. */
    fun all(pageCount: Int): List<Int> = (0 until pageCount.coerceAtLeast(0)).toList()

    /**
     * The zero-based pages [text] names, in ascending order and without repeats; null when [text] is not a valid selection or names a
     * page the document does not have. A range that ends in a dash runs to the last page.
     */
    fun parse(text: String, pageCount: Int): List<Int>? {
        if (pageCount <= 0) return null
        val trimmed = text.trim().lowercase()
        if (trimmed.isEmpty()) return null
        if (trimmed in ALL_WORDS) return all(pageCount)
        val pages = TreeSet<Int>()
        for (part in trimmed.split(',')) {
            val piece = part.trim()
            if (piece.isEmpty()) return null
            val dash = piece.indexOf('-')
            if (dash < 0) {
                val page = piece.toIntOrNull() ?: return null
                if (page !in 1..pageCount) return null
                pages += page - 1
            } else {
                val from = piece.substring(0, dash).trim().toIntOrNull() ?: return null
                val toText = piece.substring(dash + 1).trim()
                val to = if (toText.isEmpty()) pageCount else toText.toIntOrNull() ?: return null
                if (from !in 1..pageCount || to !in 1..pageCount || to < from) return null
                for (page in from..to) pages += page - 1
            }
        }
        return pages.toList()
    }
}
