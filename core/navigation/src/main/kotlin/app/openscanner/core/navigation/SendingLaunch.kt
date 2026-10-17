// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import android.content.ComponentName
import android.content.Intent

/**
 * The intent a notification about a send opens: the Sending list (phase 2.4, FR-SND-007).
 *
 * It lives here, not in the sending feature, because the app's launch routing reads the action and the feature must not be
 * named by the app's entry points. `LaunchRoutes` maps [ACTION] to [SendingRoute].
 */
object SendingLaunch {
    const val ACTION = "app.openscanner.action.OPEN_SENDING"

    private const val MAIN_ACTIVITY = "app.openscanner.app.MainActivity"

    /** The intent that opens the Sending list in the app installed as [packageName]. */
    fun intent(packageName: String): Intent = Intent(ACTION)
        .setComponent(ComponentName(packageName, MAIN_ACTIVITY))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}
