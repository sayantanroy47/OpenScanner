// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.layout

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The three window classes of the adaptive layout (FR-UX-008): compact phones, medium (a foldable unfolded, a small
 * tablet, a split window) and expanded (tablets, ChromeOS, DeX).
 *
 * The breakpoints are Material 3's, so a screen that follows the Material guidance and a screen built from these
 * classes agree about where a layout changes. The mapping is plain arithmetic on dp values, so it is tested on the
 * host without a window.
 */
enum class OsWindowClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
    ;

    companion object {
        /** Width from which a window is medium. Below it is compact. */
        const val MEDIUM_WIDTH_DP: Float = 600f

        /** Width from which a window is expanded. */
        const val EXPANDED_WIDTH_DP: Float = 840f

        /** Height from which a window is medium. Below it is compact. */
        const val MEDIUM_HEIGHT_DP: Float = 480f

        /** Height from which a window is expanded. */
        const val EXPANDED_HEIGHT_DP: Float = 900f

        /** The class of a window [widthDp] wide. */
        fun forWidth(widthDp: Float): OsWindowClass = when {
            widthDp >= EXPANDED_WIDTH_DP -> EXPANDED
            widthDp >= MEDIUM_WIDTH_DP -> MEDIUM
            else -> COMPACT
        }

        /** The class of a window [heightDp] tall. */
        fun forHeight(heightDp: Float): OsWindowClass = when {
            heightDp >= EXPANDED_HEIGHT_DP -> EXPANDED
            heightDp >= MEDIUM_HEIGHT_DP -> MEDIUM
            else -> COMPACT
        }
    }
}

/**
 * The layout numbers that depend on the window class: how wide content may grow, how many library columns there are,
 * and how wide the dock's rail is on a wide window. Screens read these; none of them hard-codes a width of its own.
 */
object OsWindowLayout {
    /** The leading rail that replaces the bottom dock on a medium or expanded window. */
    val RailWidth: Dp = 88.dp

    /** The widest a reading column (settings, search results) may grow, by class. Compact has no cap. */
    fun contentMaxWidth(windowClass: OsWindowClass): Dp = when (windowClass) {
        OsWindowClass.COMPACT -> Dp.Infinity
        OsWindowClass.MEDIUM -> 640.dp
        OsWindowClass.EXPANDED -> 720.dp
    }

    /** Library grid columns for a pane of this class. */
    fun libraryColumns(windowClass: OsWindowClass): Int = when (windowClass) {
        OsWindowClass.COMPACT -> 2
        OsWindowClass.MEDIUM -> 3
        OsWindowClass.EXPANDED -> 4
    }

    /** Whether the dock becomes a rail on a window of this class. */
    fun usesRail(windowClass: OsWindowClass): Boolean = windowClass != OsWindowClass.COMPACT
}
