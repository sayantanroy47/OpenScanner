// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.searchable

import app.openscanner.engine.pdf.text.TextLayerState

/**
 * What "Make searchable" does with a page that already has text (FR-OCR-015).
 *
 * - [SKIP_PAGES_WITH_TEXT]: a page with any text layer keeps it; only the pages with no text are read.
 * - [REDO_BAD_LAYER]: as [SKIP_PAGES_WITH_TEXT], but a page whose text layer is garbled is read too, and gets a fresh layer
 *   on top of the bad one (FR-OCR-008).
 * - [FORCE]: every page is read, whatever it held. The pages are drawn again, so an old layer cannot survive underneath.
 */
enum class SearchableMode {
    SKIP_PAGES_WITH_TEXT,
    REDO_BAD_LAYER,
    FORCE,
    ;

    companion object {
        val DEFAULT: SearchableMode = SKIP_PAGES_WITH_TEXT

        fun fromName(name: String?): SearchableMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** How the result is written: a layer added to the existing file, or the whole document drawn again. */
enum class SearchableStrategy {
    /** The existing file is kept and the layers are appended to it (incremental save). Cheap, and the pages are untouched. */
    INCREMENTAL,

    /** Every page is drawn as a picture with its layer, and a new file is written. Used when an old layer must not survive. */
    REWRITE,
}

/** The decisions for one document: which pages are read, and how the result is written. */
data class SearchablePlan(val mode: SearchableMode, val pages: List<Int>, val strategy: SearchableStrategy) {
    /** The pages that already had text and keep it. */
    fun keptPages(pageCount: Int): List<Int> = (0 until pageCount).filter { it !in pages }
}

/**
 * Decides which pages of a document need reading, from each page's text-layer state (FR-OCR-008, FR-OCR-015). Pure, so the
 * decision is the same whatever the screen or the worker that asks for it.
 */
object SearchablePlanner {
    fun plan(mode: SearchableMode, states: List<TextLayerState>): SearchablePlan {
        val pages = states.indices.filter { index ->
            when (mode) {
                SearchableMode.SKIP_PAGES_WITH_TEXT -> states[index] == TextLayerState.ABSENT
                SearchableMode.REDO_BAD_LAYER -> states[index] != TextLayerState.USABLE
                SearchableMode.FORCE -> true
            }
        }
        val strategy = if (mode == SearchableMode.FORCE) SearchableStrategy.REWRITE else SearchableStrategy.INCREMENTAL
        return SearchablePlan(mode, pages, strategy)
    }
}
