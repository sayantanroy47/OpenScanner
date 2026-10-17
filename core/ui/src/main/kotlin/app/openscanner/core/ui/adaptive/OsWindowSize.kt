// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.adaptive

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.Posture
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.separatingHorizontalHingeBounds
import androidx.compose.material3.adaptive.separatingVerticalHingeBounds
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import app.openscanner.core.designsystem.layout.OsWindowClass

/**
 * The size and posture of the window the app is in (FR-UX-008), read once by the app shell and handed to every screen
 * through [LocalOsWindowSize].
 *
 * The width and height are in dp, and the classes are derived from them, so a screen asks "is this wide?" rather than
 * comparing pixels. The posture is the folding state: a tabletop fold, and the vertical hinge a layout must not place
 * content across.
 */
@Immutable
data class OsWindowSize(
    val widthDp: Float,
    val heightDp: Float,
    /** A foldable held half open on a flat surface: the top half is the screen, the bottom half is for controls. */
    val isTabletop: Boolean = false,
    /** Bounds of the vertical hinges that separate two halves of the window. Content stays off them. */
    val verticalHingeBounds: List<Rect> = emptyList(),
    /**
     * The bottom edge, in window pixels, of the horizontal hinge a tabletop fold rests on: the top half is the screen
     * and the bottom half is for controls. Null when the window is not a tabletop with a separating hinge.
     */
    val tabletopHingeBottomPx: Float? = null,
) {
    val width: OsWindowClass get() = OsWindowClass.forWidth(widthDp)

    val height: OsWindowClass get() = OsWindowClass.forHeight(heightDp)

    /** Wider than tall. ChromeOS, DeX and a phone turned sideways. */
    val isLandscape: Boolean get() = widthDp > heightDp

    /** True when a vertical hinge splits the window, so a two-pane layout must not straddle it. */
    val hasVerticalHinge: Boolean get() = verticalHingeBounds.isNotEmpty()

    /** True when the window is a tabletop fold with its hinge known: controls go in the bottom half (FR-UX-008). */
    val hasTabletopHinge: Boolean get() = tabletopHingeBottomPx != null

    companion object {
        /** A compact portrait phone: what a screen gets when nothing above it provided a size. */
        val Compact: OsWindowSize = OsWindowSize(widthDp = 0f, heightDp = 0f)

        /** The window described by its size and the posture the window manager reports. */
        @OptIn(ExperimentalMaterial3AdaptiveApi::class)
        fun of(widthDp: Float, heightDp: Float, posture: Posture): OsWindowSize = OsWindowSize(
            widthDp = widthDp,
            heightDp = heightDp,
            isTabletop = posture.isTabletop,
            verticalHingeBounds = posture.separatingVerticalHingeBounds,
            tabletopHingeBottomPx = if (posture.isTabletop) {
                posture.separatingHorizontalHingeBounds.firstOrNull()?.bottom
            } else {
                null
            },
        )
    }
}

/**
 * The window size for the whole composition (FR-UX-008). The app shell provides it once; before that, and in a preview,
 * every screen reads [OsWindowSize.Compact], which is the single-pane layout the app shipped with.
 */
val LocalOsWindowSize = staticCompositionLocalOf { OsWindowSize.Compact }

/**
 * Provides the live window size and folding posture to [content]. It reads the window's bounds and the
 * `WindowInfoTracker` folding features through the adaptive window info, and it recomposes when the window is resized,
 * folded or moved to another display.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun ProvideOsWindowSize(content: @Composable () -> Unit) {
    val info = currentWindowAdaptiveInfoV2()
    val density = LocalDensity.current.density
    val pixels = LocalWindowInfo.current.containerSize
    val size = OsWindowSize.of(
        widthDp = pixels.width / density,
        heightDp = pixels.height / density,
        posture = info.windowPosture,
    )
    CompositionLocalProvider(LocalOsWindowSize provides size, content = content)
}
