// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.security.applock.AppLockMachine
import app.openscanner.core.security.applock.AppLockMachineState
import app.openscanner.core.security.applock.AttemptBackoff
import app.openscanner.core.security.secrets.PinHasher
import app.openscanner.core.security.secrets.PinPolicy
import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.feature.applock.api.AppLock
import app.openscanner.feature.applock.api.AppLockState
import app.openscanner.feature.applock.api.LockTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The app lock: the PIN, the biometric, the timeout and the wrong-PIN backoff, behind one object (FR-SEC-004, FR-SEC-005).
 *
 * The state is [AppLockMachine]'s; this class feeds it events (start, background, foreground, lock-now) and applies the
 * person's decisions to storage. The switches live in [TypedSettingsStore]; the PIN's salted hash lives in the
 * [SecretStore], so it is sealed under the Keystore-wrapped key like every other secret.
 *
 * **Changing the lock needs authentication, and the rule is enforced here, not only on screen.** Turning the lock off,
 * changing the PIN, the timeout or the biometric switch take an [Authorization], which only [verifyPin] or
 * [biometricPassed] make, and which lasts [AUTHORIZATION_MILLIS]. A caller without one is refused.
 *
 * @param biometricAvailable whether the device has a strong biometric enrolled right now. A function, because it is asked
 *   again each time the state is published: enrolling a fingerprint while the app runs must take effect.
 */
class AppLockController(
    private val settings: TypedSettingsStore<SecuritySettings>,
    private val secrets: SecretStore,
    private val hasher: PinHasher,
    private val clock: LockClock,
    private val biometricAvailable: () -> Boolean,
    private val scope: CoroutineScope,
) : AppLock {
    private val machine = MutableStateFlow(AppLockMachine.Unknown)
    private val current = MutableStateFlow(SecuritySettings.Default)
    private val published = MutableStateFlow<AppLockState>(AppLockState.Unknown)

    /** Serialises writes to the settings and the PIN, so two taps cannot both count as the first wrong PIN. */
    private val writes = Mutex()

    override val state: StateFlow<AppLockState> = published.asStateFlow()

    /** The switches as stored. The screens read these; only this class writes them. */
    val securitySettings: StateFlow<SecuritySettings> = current.asStateFlow()

    /** Reads the stored settings and decides the first state. Called once, at process start. */
    fun start(): Job = scope.launch {
        val stored = settings.get()
        current.value = stored
        val enabled = stored.lockEnabled || pinRecordPresent()
        machine.update { if (it.known) it else AppLockMachine.coldStart(enabled) }
        publish()
        settings.flow.collect { latest ->
            current.value = latest
            publish()
        }
    }

    /** Whether a strong biometric can be used on this device now. */
    fun canUseBiometric(): Boolean = biometricAvailable()

    /** The app left the foreground. Starts the timeout, if the app is unlocked. */
    fun onBackgrounded() = transition { AppLockMachine.backgrounded(it, clock.elapsedMillis()) }

    /** The app is in front again. Locks it if it was away for at least the timeout. */
    fun onForegrounded() = transition { AppLockMachine.foregrounded(it, clock.elapsedMillis(), timeoutMillis()) }

    override fun lockNow() = transition { AppLockMachine.lockNow(it) }

    override suspend fun isLockSet(): Boolean = isEnabled(current.value)

    /**
     * Checks [pin] against the stored hash.
     *
     * Refused without checking while a wrong-PIN wait is running: the wait is what makes guessing slow, and a check that
     * ran anyway would let a guess skip it. A right PIN unlocks the app and returns an [Authorization]; a wrong one counts,
     * and may start a wait ([AttemptBackoff]).
     */
    suspend fun verifyPin(pin: String): PinCheck = writes.withLock {
        val stored = settings.get()
        if (!isEnabled(stored)) return@withLock PinCheck.NotSet
        val now = clock.wallMillis()
        if (stored.lockedUntilEpochMillis > now) {
            return@withLock PinCheck.BackingOff(waitMillis = stored.lockedUntilEpochMillis - now)
        }
        val record = readRecord() ?: return@withLock PinCheck.Unavailable
        val matches = withContext(Dispatchers.Default) { hasher.verify(pin, record) }
        if (matches) {
            settings.update { it.copy(failedAttempts = 0, lockedUntilEpochMillis = 0L) }
            transition { AppLockMachine.unlocked(it) }
            PinCheck.Accepted(newAuthorization())
        } else {
            val failures = stored.failedAttempts + 1
            val delay = AttemptBackoff.delayAfter(failures)
            settings.update {
                it.copy(failedAttempts = failures, lockedUntilEpochMillis = if (delay > 0) now + delay else 0L)
            }
            PinCheck.Wrong(
                freeAttemptsLeft = (AttemptBackoff.FREE_ATTEMPTS - failures).coerceAtLeast(0),
                waitMillis = delay,
            )
        }
    }

    /**
     * Called after the system biometric prompt has succeeded. Unlocks the app if it is locked, and returns an
     * [Authorization] for the changes that need one.
     */
    fun biometricPassed(): Authorization {
        transition { AppLockMachine.unlocked(it) }
        return newAuthorization()
    }

    /**
     * Sets up the lock with [pin]. Returns false, and changes nothing, when the PIN is not four to eight digits or a lock
     * is already set up (use [changePin] for that).
     */
    suspend fun enable(pin: String, timeout: LockTimeout, biometric: Boolean): Boolean = writes.withLock {
        if (!PinPolicy.isValid(pin) || isEnabled(settings.get())) return@withLock false
        val record = withContext(Dispatchers.Default) { hasher.hash(pin) }
        // The PIN is sealed before the switch is turned on. The other order would leave a lock with no PIN to open it.
        secrets.put(PIN_NAME, record.encodeToByteArray())
        settings.update { stored ->
            SecuritySettings(
                lockEnabled = true,
                lockTimeout = timeout.name,
                biometricUnlock = biometric && biometricAvailable(),
                blockScreenshots = stored.blockScreenshots,
            )
        }
        transition { AppLockMachine.enabled(it) }
        true
    }

    /**
     * Turns the lock off and removes the PIN. Needs an [Authorization]; returns false without one.
     *
     * The switch is cleared before the PIN is removed. If the process dies between the two, the lock stays on with its
     * PIN, which is the safe way round.
     */
    suspend fun disable(authorization: Authorization?): Boolean = writes.withLock {
        if (!isAuthorized(authorization)) return@withLock false
        settings.update { it.copy(lockEnabled = false, biometricUnlock = false, failedAttempts = 0, lockedUntilEpochMillis = 0L) }
        secrets.remove(PIN_NAME)
        transition { AppLockMachine.disabled(it) }
        true
    }

    /** Replaces the PIN. Needs an [Authorization] and a valid new PIN; returns false otherwise. */
    suspend fun changePin(authorization: Authorization?, newPin: String): Boolean = writes.withLock {
        if (!isAuthorized(authorization) || !PinPolicy.isValid(newPin)) return@withLock false
        val record = withContext(Dispatchers.Default) { hasher.hash(newPin) }
        secrets.put(PIN_NAME, record.encodeToByteArray())
        settings.update { it.copy(failedAttempts = 0, lockedUntilEpochMillis = 0L) }
        true
    }

    /** Changes how long the app may be away before it locks. Needs an [Authorization]. */
    suspend fun setTimeout(authorization: Authorization?, timeout: LockTimeout): Boolean = writes.withLock {
        if (!isAuthorized(authorization)) return@withLock false
        settings.update { it.copy(lockTimeout = timeout.name) }
        true
    }

    /**
     * Turns the biometric unlock on or off. Needs an [Authorization]. Turning it on needs a biometric on the device, and is
     * refused without one.
     */
    suspend fun setBiometric(authorization: Authorization?, on: Boolean): Boolean = writes.withLock {
        if (!isAuthorized(authorization) || (on && !biometricAvailable())) return@withLock false
        settings.update { it.copy(biometricUnlock = on) }
        true
    }

    /** Marks the window secure, or not. Not an authentication matter: it makes the app harder to copy, and never less safe. */
    suspend fun setBlockScreenshots(on: Boolean) = writes.withLock {
        settings.update { it.copy(blockScreenshots = on) }
    }

    private fun transition(change: (AppLockMachineState) -> AppLockMachineState) {
        machine.update(change)
        publish()
    }

    private fun publish() {
        val now = machine.value
        published.value = when {
            !now.known -> AppLockState.Unknown
            now.locked -> AppLockState.Locked(biometricOffered = current.value.biometricUnlock && biometricAvailable())
            else -> AppLockState.Open
        }
    }

    private fun timeoutMillis(): Long = LockTimeout.fromName(current.value.lockTimeout).millis

    private suspend fun isEnabled(stored: SecuritySettings): Boolean = stored.lockEnabled || pinRecordPresent()

    private suspend fun pinRecordPresent(): Boolean = runCatching { secrets.contains(PIN_NAME) }.getOrDefault(false)

    /** The stored hash, or null when it cannot be read (absent, tampered, or the Keystore is unavailable). */
    private suspend fun readRecord(): String? =
        runCatching { secrets.get(PIN_NAME)?.decodeToString() }.getOrNull()

    private fun newAuthorization(): Authorization = Authorization(clock.elapsedMillis() + AUTHORIZATION_MILLIS)

    private fun isAuthorized(authorization: Authorization?): Boolean =
        authorization != null && clock.elapsedMillis() < authorization.expiresAtMillis

    companion object {
        /** The secret-store entry that holds the PIN's hash record. */
        const val PIN_NAME = "app_lock.pin"

        /** How long a PIN or biometric check allows the sensitive changes that follow it. Two minutes. */
        const val AUTHORIZATION_MILLIS = 2 * 60_000L
    }
}

/**
 * Proof that the person has just authenticated, for the changes that need it. Only [AppLockController] creates one.
 */
class Authorization internal constructor(internal val expiresAtMillis: Long)

/** The outcome of checking a PIN. */
sealed interface PinCheck {
    /** The PIN was right; the app is unlocked and [authorization] allows the changes that need it. */
    data class Accepted(val authorization: Authorization) : PinCheck

    /** The PIN was wrong. [freeAttemptsLeft] wrong tries are still free; [waitMillis] is the wait this one started (zero if none). */
    data class Wrong(val freeAttemptsLeft: Int, val waitMillis: Long) : PinCheck

    /** A wrong-PIN wait is running. Nothing was checked. */
    data class BackingOff(val waitMillis: Long) : PinCheck

    /** No lock is set up, so there is no PIN to check. */
    data object NotSet : PinCheck

    /** The stored PIN cannot be read. The person is told, and can only clear the app's data to start again. */
    data object Unavailable : PinCheck
}
