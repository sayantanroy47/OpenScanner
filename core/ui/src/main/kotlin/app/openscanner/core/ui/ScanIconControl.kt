// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * The optional second launcher icon that opens straight onto the camera (M1 1.13-01).
 *
 * The icon is a component of the application, which only the shell can switch; the Scanning settings row that offers it only
 * needs to ask whether it is on and to turn it on or off. The shell provides this; a screen drawn outside it (a preview, a
 * test) gets null and simply does not draw the row.
 */
interface ScanIconControl {
    /** True when the icon is on, read from the system each time so the row cannot disagree with the launcher. */
    fun isEnabled(): Boolean

    fun setEnabled(enabled: Boolean)
}

val LocalScanIconControl = compositionLocalOf<ScanIconControl?> { null }
