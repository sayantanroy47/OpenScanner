// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document
import app.openscanner.core.ui.DoMoreEntry

/**
 * One tool the "Do more" sheet offers for a document: the tool, and the screen it opens for that document (R.6).
 *
 * The sheet draws it through [DoMoreEntry], so the label and icon come from the action and core:ui never names this type.
 */
data class DocumentTool(val action: DocumentAction, val destination: NavKey) : DoMoreEntry {
    override val labelRes: Int get() = action.labelRes
    override val icon: ImageVector get() = action.icon
}

/**
 * The "Do more" offer for one document (R.6, T2): the first two likely tools as [top] tiles, the rest that apply as [rest] rows,
 * and the tools folded under Advanced as [advanced], shown last. "All tools" is the sheet's own row, not part of the offer.
 *
 * The document screen and the viewer both show this offer, so a document gets the same ranking wherever it is opened.
 */
data class DoMoreOffer(
    val top: List<DocumentTool>,
    val rest: List<DocumentTool>,
    val advanced: List<DocumentTool>,
) {
    /** The number of tools in the offer, not counting "All tools". */
    val size: Int get() = top.size + rest.size + advanced.size

    companion object {
        /** How many top tools the sheet shows as tiles (the glossary's "top two as tiles"). */
        const val TILE_COUNT: Int = 2

        /** An offer with no tools: the document is unknown, or no action applies to it. */
        val EMPTY: DoMoreOffer = DoMoreOffer(top = emptyList(), rest = emptyList(), advanced = emptyList())
    }
}

/**
 * The "Do more" offer for [document]. Each action that applies is ranked by its [DocumentAction.rank]; the sheet takes the first
 * two [Rank.TOP] actions as tiles (in rank, then order), the rest that apply follow in the same order, and the [Rank.ADVANCED]
 * ones come last. Pure, so the ranking is tested on the JVM with no repository.
 */
fun rankedOfferFor(document: Document?, actions: Set<DocumentAction>): DoMoreOffer {
    if (document == null) return DoMoreOffer.EMPTY
    val ranked = actions
        .map { it to it.rank(document) }
        .filter { (_, rank) -> rank != Rank.NONE }
        .sortedWith(compareBy<Pair<DocumentAction, Rank>>({ it.second.ordinal }, { it.first.order }, { it.first.id }))
    val tiles = ranked.filter { it.second == Rank.TOP }.take(DoMoreOffer.TILE_COUNT)
    val rest = ranked.filter { it.second != Rank.ADVANCED && it !in tiles }
    val advanced = ranked.filter { it.second == Rank.ADVANCED }
    return DoMoreOffer(
        top = tiles.map { DocumentTool(it.first, it.first.destinationFor(document)) },
        rest = rest.map { DocumentTool(it.first, it.first.destinationFor(document)) },
        advanced = advanced.map { DocumentTool(it.first, it.first.destinationFor(document)) },
    )
}
