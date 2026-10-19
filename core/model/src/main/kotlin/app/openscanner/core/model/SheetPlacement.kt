// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * Where one captured page goes on a composed sheet, in millimetres from the sheet's top-left corner (M1 1.7-03).
 *
 * A mode that composes several pages onto one sheet - an ID card's two sides - decides the geometry, because only
 * the mode knows that a card is 85.6 x 54 mm; the host turns millimetres into pixels at the resolution it renders at.
 * Millimetres rather than pixels is what makes "true size" a statement a test can check.
 */
data class SheetPlacement(
    val pageId: PageId,
    val leftMm: Float,
    val topMm: Float,
    val widthMm: Float,
    val heightMm: Float,
)
