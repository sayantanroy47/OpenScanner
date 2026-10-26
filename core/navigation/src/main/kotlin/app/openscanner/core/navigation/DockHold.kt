// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Whether a screen has taken the dock's place (Milestone R, R.4 fix): the library's selection bar is up, so the dock steps aside and
 * the bar sits where it was. A screen sets [held] while it is in that mode and clears it when it leaves; the shell reads it and hides
 * the dock. A screen drawn with no shell (a screenshot, a preview) reads the default holder, which nothing else reads.
 */
class DockHold {
    var held: Boolean by mutableStateOf(false)
}

/** The app's dock hold, provided once by the shell. */
val LocalDockHold = compositionLocalOf { DockHold() }
