// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Feeds the process's foreground and background into the lock (FR-SEC-004).
 *
 * It watches the **process**, not an activity: the app has several activities (the main one, scan-for-result, import), and
 * moving between them is not leaving the app. The process owner also waits a moment before it reports that the app has
 * gone, so a screen that only briefly covers the app does not start the timeout.
 *
 * Call once, from `Application.onCreate`, on the main thread.
 */
fun AppLockController.observeProcessLifecycle(owner: LifecycleOwner = ProcessLifecycleOwner.get()) {
    owner.lifecycle.addObserver(
        LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> onBackgrounded()
                Lifecycle.Event.ON_START -> onForegrounded()
                else -> Unit
            }
        },
    )
}
