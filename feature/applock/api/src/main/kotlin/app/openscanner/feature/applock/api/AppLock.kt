// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.api

import kotlinx.coroutines.flow.StateFlow

/**
 * The app lock, as the rest of the app sees it (FR-SEC-004).
 *
 * A feature that holds content of its own, such as the private vault (FR-SEC-010) or a DocumentsProvider (FR-INT-003),
 * reads [state] and does not show that content while it is [AppLockState.Locked]. It does not need to know how the lock is
 * opened, which is why this contract stays this small.
 */
interface AppLock {
    /** Whether the app is open, locked, or not yet known. Emits the current value to a new collector. */
    val state: StateFlow<AppLockState>

    /** Locks the app now, if the person has a lock set up. Used by the shell and by a Quick Settings tile. */
    fun lockNow()

    /**
     * Whether the person has an app lock set up: the switch is on, or a PIN is on record. A feature that protects an item behind the
     * lock (a sensitive card, FR-LIB-016) offers that protection only when this is true, because a lock that is not set up cannot
     * ask for anything.
     */
    suspend fun isLockSet(): Boolean
}

/** The lock's state. */
sealed interface AppLockState {
    /** The stored settings have not been read yet. Show nothing that is the person's, and claim nothing. */
    data object Unknown : AppLockState

    /** Content may be shown. True when there is no lock, or when the person has just unlocked. */
    data object Open : AppLockState

    /**
     * The lock is up. [biometricOffered] is true when the lock screen should offer the system biometric prompt as well as
     * the PIN.
     */
    data class Locked(val biometricOffered: Boolean) : AppLockState
}

/**
 * How long the app may be in the background before the lock comes up again (FR-SEC-004).
 *
 * The [millis] are what the state machine compares against. [IMMEDIATELY] is zero, so every return to the app locks it.
 */
enum class LockTimeout(val millis: Long) {
    IMMEDIATELY(0L),
    ONE_MINUTE(60_000L),
    FIVE_MINUTES(5 * 60_000L),
    FIFTEEN_MINUTES(15 * 60_000L),
    ONE_HOUR(60 * 60_000L),
    ;

    companion object {
        /** The option for a stored name, or [ONE_MINUTE] when the name is unknown. */
        fun fromName(name: String): LockTimeout = entries.firstOrNull { it.name == name } ?: ONE_MINUTE
    }
}
