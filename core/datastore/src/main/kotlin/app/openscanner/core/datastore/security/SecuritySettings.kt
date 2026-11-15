// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.security

import app.openscanner.core.datastore.ValidatedSettings
import kotlinx.serialization.Serializable

/**
 * The app lock and screen-security switches (FR-SEC-004, FR-SEC-006).
 *
 * Nothing secret is in here. The PIN is kept as a hash in the secret store (FR-SEC-005); this file says only whether a
 * lock is set up and how it behaves, so it can be read on every launch without touching the Keystore.
 *
 * The lock timeout is stored as the name of its option, a string, because `core:datastore` does not depend on the feature
 * that defines the options. An unknown name is read by the feature as the default.
 *
 * The wrong-PIN counter and its lock-out deadline live here, so a process death does not reset the backoff. The deadline
 * is wall-clock time, because a monotonic clock does not survive a reboot.
 */
@Serializable
data class SecuritySettings(
    /** True once a PIN is set. The PIN itself is in the secret store. */
    val lockEnabled: Boolean = false,
    /** The name of the chosen `LockTimeout`. */
    val lockTimeout: String = DEFAULT_TIMEOUT,
    /** Whether the system biometric prompt may unlock the app, in place of the PIN. */
    val biometricUnlock: Boolean = false,
    /** Whether the window is marked secure: no screenshots, no screen recording, and a blank thumbnail. */
    val blockScreenshots: Boolean = false,
    /** Wrong PINs in a row, since the last right one or the last time the lock was set up. */
    val failedAttempts: Int = 0,
    /** Wall-clock time (epoch milliseconds) before which PIN attempts are refused; zero when they are not. */
    val lockedUntilEpochMillis: Long = 0L,
) : ValidatedSettings<SecuritySettings> {
    /**
     * A negative counter or deadline never comes from this app. Read from a restored or edited file, a negative [failedAttempts]
     * makes the backoff start far below zero, so that many wrong PINs go by with no delay (R12a-006). Both are kept at zero or above.
     */
    override fun validated(): SecuritySettings = copy(
        failedAttempts = failedAttempts.coerceAtLeast(0),
        lockedUntilEpochMillis = lockedUntilEpochMillis.coerceAtLeast(0L),
    )

    companion object {
        val Default = SecuritySettings()

        /** The settings store the lock and screen switches are kept in. */
        const val STORE = "security"

        /** One minute: long enough that a quick trip to another app does not ask for the PIN, short enough to matter. */
        const val DEFAULT_TIMEOUT = "ONE_MINUTE"
    }
}
