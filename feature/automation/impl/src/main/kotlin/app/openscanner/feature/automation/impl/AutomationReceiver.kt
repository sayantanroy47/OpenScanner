// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Reads the extras of a received intent. A value of any type is read as text, and one that cannot be read is absent. */
internal class IntentCommandExtras(private val intent: Intent) : CommandExtras {
    override fun string(name: String): String? = runCatching { intent.extras?.get(name)?.toString() }.getOrNull()
}

/**
 * The key path to EXPORT, UPLOAD and QUERY (M7 7.5, decision D10). It has no permission and no intent filter, so a caller names it
 * explicitly and sends the automation key in `app.openscanner.extra.KEY`.
 */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        receiveAutomation(context, intent, goAsync(), permissionEnforced = false)
    }
}

/**
 * The permission path to the same commands. The system delivers a broadcast here only to a caller that holds
 * `${applicationId}.permission.AUTOMATE`, so the guard takes the permission as proof.
 */
class AutomationPermittedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        receiveAutomation(context, intent, goAsync(), permissionEnforced = true)
    }
}

/** Hands a received broadcast to the service, and finishes its pending result once the work has ended. */
private fun receiveAutomation(
    context: Context,
    intent: Intent,
    pending: BroadcastReceiver.PendingResult,
    permissionEnforced: Boolean,
) {
    val service = (context.applicationContext as? AutomationHost)?.automationService
    if (service == null) {
        pending.finish()
        return
    }
    service.submit(
        action = intent.action,
        extras = IntentCommandExtras(intent),
        permissionEnforced = permissionEnforced,
        scanOnly = false,
    ) { pending.finish() }
}
