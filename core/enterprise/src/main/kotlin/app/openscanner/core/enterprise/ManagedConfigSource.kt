// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The managed configuration in force, read from the platform (FR-INT-004, D13).
 *
 * `RestrictionsManager` returns what the administrator set for this app. The platform sends `ACTION_APPLICATION_RESTRICTIONS_CHANGED`
 * when it changes, and that broadcast can only be received by a receiver registered at run time, so this class registers one and
 * lives as long as the process does (it is created once, in the app's container). Reading a value that cannot be read gives
 * [ManagedConfig.NONE]: a broken management tool must not stop the app, and it does not turn the restrictions off either, because
 * the platform reports what is set rather than what was meant.
 */
class ManagedConfigSource(private val context: Context) {
    private val current = MutableStateFlow(read())

    /** The configuration now in force. It changes when the platform reports a change. */
    val config: StateFlow<ManagedConfig> = current.asStateFlow()

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                current.value = read()
            }
        }
        // A protected system broadcast, so it is not exported to other apps. The platform call is used rather than ContextCompat's:
        // before API 33 ContextCompat guards a not-exported receiver with an app permission, which the system's sender does not need.
        val filter = IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    private fun read(): ManagedConfig = runCatching {
        val restrictions = context.getSystemService(RestrictionsManager::class.java)?.applicationRestrictions
        if (restrictions == null) ManagedConfig.NONE else ManagedConfig.parse { key -> restrictions.get(key) }
    }.getOrDefault(ManagedConfig.NONE)
}
