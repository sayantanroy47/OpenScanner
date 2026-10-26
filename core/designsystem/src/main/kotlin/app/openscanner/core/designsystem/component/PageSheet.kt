// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.LocalOsTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeRegistry

/** What a page on the desk is telling you about the job working on it (the workbench's states, X2). */
enum class PageRing {
    /** Nothing: the page as it is. */
    NONE,

    /** A job is working on this page: a saffron ring. */
    WORKING,

    /** This page broke the job: an error ring, so the person sees which page. */
    FAILED,
}

/**
 * One page lying on the desk, large: white paper with the page's 3 dp corners and the paper shadow, an optional
 * [tilt] (the board leans the workbench page −1.2°), and a [ring] while a job works on it or after it failed there.
 * What the tool shows goes in [content] (the live preview), which fills the page; size it from outside with an
 * aspect ratio (A4 is 210 : 297).
 *
 * The same paper as `PaperStack`'s top page, so a page reads the same on the desk, in the library and in the review.
 */
@Composable
fun OsPageSheet(
    modifier: Modifier = Modifier,
    tilt: Float = 0f,
    ring: PageRing = PageRing.NONE,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val colors = OsTheme.colors
    val dark = OsTheme.spec.dark
    val shadow = if (dark) Color.Black.copy(alpha = 0.5f) else Color(0xFF3C2D14).copy(alpha = 0.32f)
    val shape = RoundedCornerShape(OsTheme.shape.page)
    val ringModifier = when (ring) {
        PageRing.NONE -> Modifier
        PageRing.WORKING -> Modifier.border(2.dp, colors.accent, shape)
        PageRing.FAILED -> Modifier.border(2.dp, colors.error, shape)
    }
    Box(
        modifier
            .graphicsLayer { rotationZ = tilt }
            .shadow(14.dp, shape, ambientColor = shadow, spotColor = shadow)
            .clip(shape)
            .background(Color.White)
            .then(ringModifier),
    ) {
        OnWhitePaper { content() }
    }
}

/**
 * Content drawn on a white sheet of paper: [LocalOnWhitePaper] is set, and in a dark theme the theme family's light colours stand in,
 * so text and icons on the page are dark ink on white. With the dark theme's own colours the workbench's empty page read near-white
 * on white (critique 2026-10-26: Merge and Images to PDF said nothing anyone could see).
 */
@Composable
fun OnWhitePaper(content: @Composable () -> Unit) {
    val spec = OsTheme.spec
    val onPaper = if (spec.dark) spec.copy(dark = false, colors = ThemeRegistry.byId(spec.familyId).light) else spec
    CompositionLocalProvider(LocalOnWhitePaper provides true, LocalOsTheme provides onPaper) { content() }
}

/** A4's width to height, the page most tools lay out on. */
const val A4_ASPECT: Float = 210f / 297f
