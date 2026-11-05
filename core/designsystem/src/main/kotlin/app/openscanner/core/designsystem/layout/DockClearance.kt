// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How far from the bottom edge a browsing screen's content must stop while the dock is drawn over it.
 *
 * The shell provides it: the dock and its orb float over the screens on the four top-level stops, and a list or a footer that runs
 * to the bottom edge sat under the bar (critique 2026-10-26: the Settings footer, the empty Library's notice). The value is the height
 * of the dock above the navigation bar plus a little air, and it is 0 wherever no bottom dock is drawn: a rail on a wide window, a
 * detail pane, the camera, a sheet. A screen that scrolls pads its list's content by this, and so does [OsScreen]'s body.
 *
 * **It does not include the navigation bar.** Every consumer pads for the bar itself, with the consumption-aware modifier
 * (`navigationBarsPadding()` on the list or on a trailing `Spacer`), so the bar is never counted twice. Checked screen by screen
 * on 2026-11-05 (N1): Library, Find, Tools, All tools, Settings and its pages, the review prompt and the shell's snackbar all
 * pad for the bar. A new consumer must too, or its last row sits under the system's back and home buttons.
 */
val LocalDockClearance = compositionLocalOf<Dp> { 0.dp }

/**
 * The least room a scrolling page keeps under its last row, above the navigation bar, where no dock stands over it. Without it a
 * settings page's last row sat flush on the system's back and home buttons, 20 px above them, and read as cut (device pass D5-006).
 */
val ListEndAir: Dp = 24.dp

/**
 * The room under a scrolling page's last row, not counting the navigation bar: the dock's clearance where a dock is drawn, and
 * [ListEndAir] where none is (a pushed page, a rail). Used as the height of the trailing `Spacer` that also pads the bar.
 */
@Composable
@ReadOnlyComposable
fun listEndClearance(): Dp = maxOf(LocalDockClearance.current, ListEndAir)
