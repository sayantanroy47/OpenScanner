// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.applock

/**
 * Whether the app is locked, as a pure value (FR-SEC-004).
 *
 * @property known false until the stored settings have been read. Until then the app neither shows content nor claims
 *   to be locked, because nothing yet says which it is.
 * @property enabled the person has an app lock set up.
 * @property locked the lock is up and content must be covered.
 * @property backgroundedAtMillis when the app last left the foreground while unlocked, on the monotonic clock; null when
 *   it has not, or when the wait has already been charged to a lock.
 */
data class AppLockMachineState(
    val known: Boolean = false,
    val enabled: Boolean = false,
    val locked: Boolean = false,
    val backgroundedAtMillis: Long? = null,
)

/**
 * The lock's transitions, as functions from one state to the next (FR-SEC-004).
 *
 * The rules:
 * - **Cold start** locks at once when a lock is set up. A process that was killed while the app was in the background is
 *   a new process, and it does not inherit an unlock.
 * - **Leaving the app** starts the clock, and only if the app is unlocked. An app that is already locked has nothing to
 *   time.
 * - **Coming back** locks when the time away is at least the timeout. [LockTimeout] `Immediately` is a timeout of zero,
 *   so every return locks.
 * - **Staying away** locks too, once the time away reaches the timeout ([timedOut]): what reads the library from the
 *   background must see the lock without waiting for the app to come back.
 * - **Turning the lock on** leaves the person unlocked: they have just set the PIN, and locking them out of a lock they
 *   have only now made would be a surprise.
 * - **Turning it off** clears everything.
 *
 * Time is passed in as milliseconds on a monotonic clock, so a change of the wall clock cannot shorten or lengthen the
 * wait.
 */
object AppLockMachine {
    /** The state before the stored settings are read. */
    val Unknown = AppLockMachineState()

    /** The first state after the process starts, from the stored setting. */
    fun coldStart(enabled: Boolean): AppLockMachineState =
        AppLockMachineState(known = true, enabled = enabled, locked = enabled)

    /** The app left the foreground at [nowMillis]. */
    fun backgrounded(state: AppLockMachineState, nowMillis: Long): AppLockMachineState =
        if (state.enabled && !state.locked && state.backgroundedAtMillis == null) {
            state.copy(backgroundedAtMillis = nowMillis)
        } else {
            state
        }

    /**
     * The state at [nowMillis] while the app may still be in the background: locked once the time away has reached
     * [timeoutMillis], without waiting for the app to come back.
     *
     * The lock is not only a screen. The DocumentsProvider and the automation API serve the library while the app is in the
     * background, and they read this state; a lock applied only at the next return would let them serve it long past the
     * timeout. The wait is charged to the lock here, so a later [foregrounded] has nothing more to time.
     */
    fun timedOut(state: AppLockMachineState, nowMillis: Long, timeoutMillis: Long): AppLockMachineState {
        val since = state.backgroundedAtMillis ?: return state
        return if (state.enabled && !state.locked && nowMillis - since >= timeoutMillis) {
            state.copy(locked = true, backgroundedAtMillis = null)
        } else {
            state
        }
    }

    /** The app returned to the foreground at [nowMillis], where [timeoutMillis] is the person's chosen timeout. */
    fun foregrounded(state: AppLockMachineState, nowMillis: Long, timeoutMillis: Long): AppLockMachineState {
        val since = state.backgroundedAtMillis ?: return state
        val away = nowMillis - since
        val lockIt = state.enabled && away >= timeoutMillis
        return state.copy(locked = state.locked || lockIt, backgroundedAtMillis = null)
    }

    /** The person asked to lock now, from the shell or a tile. */
    fun lockNow(state: AppLockMachineState): AppLockMachineState =
        if (state.enabled) state.copy(locked = true, backgroundedAtMillis = null) else state

    /** A correct PIN or biometric unlock. */
    fun unlocked(state: AppLockMachineState): AppLockMachineState =
        state.copy(locked = false, backgroundedAtMillis = null)

    /** The lock was just set up; the person is in the app, so it stays open. */
    fun enabled(state: AppLockMachineState): AppLockMachineState =
        state.copy(known = true, enabled = true, locked = false, backgroundedAtMillis = null)

    /** The lock was turned off. */
    fun disabled(state: AppLockMachineState): AppLockMachineState =
        AppLockMachineState(known = true, enabled = false, locked = false, backgroundedAtMillis = null)
}
