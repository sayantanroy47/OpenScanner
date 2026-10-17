// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import app.openscanner.core.datastore.security.SecuritySettings

/**
 * What the activity's window must say about screenshots and the recents thumbnail (FR-SEC-004, FR-SEC-006).
 *
 * @property secureFlag `FLAG_SECURE`: no screenshot, no screen recording, and a blank thumbnail.
 * @property recentsScreenshots whether the system may keep a picture of the app for the recents screen (API 33 and up).
 */
data class WindowSecurity(
    val secureFlag: Boolean,
    val recentsScreenshots: Boolean,
)

/**
 * The window policy for these settings on this API level.
 *
 * - **Block screenshots** sets `FLAG_SECURE` at every API level.
 * - **Lock on, API 33 and up**: the recents thumbnail is switched off, because the system asks for it as the app goes to
 *   the background, which is exactly when the lock is about to matter.
 * - **Lock on, below 33**: the platform has no switch for the thumbnail, so `FLAG_SECURE` does the job and also blocks
 *   screenshots, which is the cost of the fallback.
 */
fun windowSecurityFor(blockScreenshots: Boolean, lockEnabled: Boolean, sdkInt: Int): WindowSecurity =
    WindowSecurity(
        secureFlag = blockScreenshots || (lockEnabled && sdkInt < Build.VERSION_CODES.TIRAMISU),
        recentsScreenshots = !(lockEnabled || blockScreenshots),
    )

/**
 * Applies the window policy for [settings] to the activity that shows this composition, and keeps it applied as the settings
 * change, so a switch in Settings takes effect on the open window at once.
 */
@Composable
fun WindowSecurityEffect(settings: SecuritySettings) {
    val activity = LocalContext.current.findActivity() ?: return
    val policy = windowSecurityFor(settings.blockScreenshots, settings.lockEnabled, Build.VERSION.SDK_INT)
    DisposableEffect(activity, policy) {
        applyWindowSecurity(activity, policy)
        onDispose { }
    }
}

/** Writes [policy] to [activity]'s window. Main thread only. */
internal fun applyWindowSecurity(activity: Activity, policy: WindowSecurity) {
    if (policy.secureFlag) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRecentsScreenshots(activity, policy.recentsScreenshots)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun setRecentsScreenshots(activity: Activity, enabled: Boolean) {
    activity.setRecentsScreenshotEnabled(enabled)
}

private tailrec fun android.content.Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
