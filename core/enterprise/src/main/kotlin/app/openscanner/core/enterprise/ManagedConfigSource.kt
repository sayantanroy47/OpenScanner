// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The managed configuration in force, read from the platform (FR-INT-004, D13).
 *
 * `RestrictionsManager` returns what the administrator set for this app. The platform sends `ACTION_APPLICATION_RESTRICTIONS_CHANGED`
 * when it changes, and that broadcast can only be received by a receiver registered at run time, so this class registers one and
 * lives as long as the process does (it is created once, in the app's container). A read that fails keeps the last configuration
 * read without error in force, rather than lifting the restrictions: a broken management tool must not stop the app, and it does
 * not turn the restrictions off either, because the platform reports what is set rather than what was meant. That last configuration
 * is kept on the device, so a cold start whose first read fails still enforces it (A11c-023). Only a device that never had a
 * configuration reads as [ManagedConfig.NONE].
 */
class ManagedConfigSource(private val context: Context) {
    /** Where the last configuration read without error is kept, private to the app. Null when the store cannot be opened. */
    private val kept: SharedPreferences? = runCatching {
        context.getSharedPreferences(KEPT_FILE, Context.MODE_PRIVATE)
    }.getOrNull()

    /** The last configuration read without error. A read that fails keeps this in force rather than lifting the restrictions. */
    private var lastRead: ManagedConfig? = loadKept()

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

    private fun read(): ManagedConfig {
        val fresh = runCatching {
            val restrictions = context.getSystemService(RestrictionsManager::class.java)?.applicationRestrictions
            if (restrictions == null) ManagedConfig.NONE else ManagedConfig.parse { key -> restrictions.get(key) }
        }.getOrNull()
        if (fresh != null && fresh != lastRead) keep(fresh)
        return choose(fresh, lastRead).also { lastRead = it }
    }

    /** The configuration kept by an earlier process, or null when none was kept or it cannot be read. */
    private fun loadKept(): ManagedConfig? = runCatching {
        val prefs = kept ?: return@runCatching null
        if (!prefs.getBoolean(KEPT_MARK, false)) return@runCatching null
        val all = prefs.all
        ManagedConfig.fromStored { key -> all[key] }
    }.getOrNull()

    /**
     * Writes [config] over the kept copy. Asynchronous, so the main thread does not wait on the disk. A write that fails leaves the
     * previous copy in place, and the next read that differs writes again.
     */
    private fun keep(config: ManagedConfig) {
        runCatching {
            val prefs = kept ?: return
            prefs.edit {
                clear()
                putBoolean(KEPT_MARK, true)
                config.toStored().forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
            }
        }
    }

    companion object {
        /** The private file the last good configuration is kept in (A11c-023). */
        private const val KEPT_FILE = "managed_config_kept"

        /** Set once a configuration has been kept, so a file with nothing in it is not read as an unrestricted configuration. */
        private const val KEPT_MARK = "kept"

        /**
         * What is in force after a read: the configuration just read, or when the read failed, the last one that was read. Only a
         * device that never had a configuration reads as [ManagedConfig.NONE]. A failed read must not lift restrictions an
         * organisation set, so it is never taken for "nothing set".
         */
        internal fun choose(fresh: ManagedConfig?, previous: ManagedConfig?): ManagedConfig = fresh ?: previous ?: ManagedConfig.NONE
    }
}
