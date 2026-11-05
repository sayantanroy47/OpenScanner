// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.domain.imaging.isFullFrame
import app.openscanner.core.model.Recipe
import app.openscanner.engine.ocr.OcrFrame

/**
 * The picture a recipe renders, as far as the boxes of a corrected text can follow it (A3-010).
 *
 * The render is the warp (the crop) followed by the quarter turn, and nothing else moves pixels in a way that a box can be
 * carried through. Filters and adjustments change colour, not place, so they keep the frame. A straightening, a paper
 * composition or an edit operation (an erase, a dewarp) does move or change pixels in ways this does not describe, so a recipe
 * that has one has no frame, and a correction made on it loses its boxes when the picture changes.
 */
object OcrFrames {
    private val QUARTER_TURNS = setOf(0, 90, 180, 270)

    /** The frame of [recipe]'s picture, or null when its geometry cannot be described. */
    fun of(recipe: Recipe): OcrFrame? {
        if (recipe.straighten != 0f || !recipe.pageSize.isDefault || recipe.ops.isNotEmpty() || recipe.unknownOps.isNotEmpty()) {
            return null
        }
        val turn = ((recipe.rotation % FULL_TURN) + FULL_TURN) % FULL_TURN
        if (turn !in QUARTER_TURNS) return null
        val quad = recipe.quad?.takeUnless { it.isFullFrame() }
        return OcrFrame(corners = quad?.points, rotation = turn)
    }

    private const val FULL_TURN = 360
}
