// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import app.openscanner.core.common.OsLog
import app.openscanner.core.ui.share.SaveToPhone
import app.openscanner.feature.sendto.api.RecentShareControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The application's side of the share chooser's report: the app holds the graph, and the graph holds the recent-app history. */
interface RecentShareHost {
    val recentShares: RecentShareControl
}

/**
 * Receives the app the person picked in the system chooser for one of this app's shares, and records it under "Recent" (R.9, D8).
 *
 * The chooser sends this only through the `PendingIntent` [ShareIntents.chooserRecording] makes, so the receiver is not exported: no
 * other app can post a pick here. The system fills in [Intent.EXTRA_CHOSEN_COMPONENT]; a broadcast without it records nothing.
 */
class ShareChoiceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val component = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_CHOSEN_COMPONENT, ComponentName::class.java) ?: return
        // "Save to phone" is this app's own target, not an app the person shares with, so it is not kept under Recent (DF1-024).
        if (component.className == SaveToPhone.ACTIVITY_CLASS_NAME) return
        val pending = goAsync()
        val recorder = (context.applicationContext as? RecentShareHost)?.recentShares
        if (recorder == null) {
            pending.finish()
            return
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                recorder.record(component)
            } catch (failed: Exception) {
                // The recent list is a convenience: a failed write loses this one pick and must not take the app down with it.
                OsLog.w("Share", "the chosen app could not be recorded: ${failed::class.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}
