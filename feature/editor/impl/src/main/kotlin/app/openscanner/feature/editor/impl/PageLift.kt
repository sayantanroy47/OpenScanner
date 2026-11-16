// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

/**
 * How far the page is lifted while the Adjust sheet is open, in pixels: the part of the page's area that the sheet covers. The page
 * is laid out in what is left above the sheet, so it is seen while its brightness, contrast and paper are changed (1.0.1).
 *
 * [sheetPx] is the sheet's height, [areaBottomPx] where the page's area ends and [windowPx] the window's height, all in the window's
 * pixels. Nothing is lifted while the sheet is closed, before its height is known, or when it ends above the page's area.
 */
internal fun pageLiftPx(open: Boolean, sheetPx: Int, areaBottomPx: Int, windowPx: Int): Int {
    if (!open || sheetPx <= 0 || windowPx <= 0) return 0
    val sheetTop = windowPx - sheetPx
    return (areaBottomPx - sheetTop).coerceAtLeast(0)
}
