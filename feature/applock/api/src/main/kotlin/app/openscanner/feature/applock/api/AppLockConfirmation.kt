// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.api

import android.content.Context

/**
 * A confirmation the person gives before a sensitive action, when the app lock is set up (FR-SEC-004; FR-SIG-002 uses it before a
 * signature is placed).
 *
 * It is the lock's own strong-biometric prompt, so it asks for nothing the lock does not already ask for. A feature that offers a
 * confirmation as a setting checks [isAvailable] first: without a lock, or without a usable strong biometric, there is nothing to
 * confirm with, and the setting is not offered.
 */
interface AppLockConfirmation {
    /** True when a confirmation can be asked now: the app lock is set and a strong biometric is usable. */
    suspend fun isAvailable(): Boolean

    /**
     * Asks for the confirmation over the activity [context] belongs to. True when the person confirmed; false when they cancelled,
     * when the prompt gave up, or when it could not be shown at all.
     */
    suspend fun confirm(context: Context, title: String, subtitle: String, cancelText: String): Boolean
}
