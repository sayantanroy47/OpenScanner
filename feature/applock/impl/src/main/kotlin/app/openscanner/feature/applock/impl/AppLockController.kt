// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.core.common.launchSafely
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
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
 * **Changing the lock needs the PIN, and the rule is enforced here, not only on screen.** Turning the lock off, changing
 * the PIN, the timeout or the biometric switch take an [Authorization], which only a correct [verifyPin] makes, and which
 * lasts [AUTHORIZATION_MILLIS]. A caller without one is refused. A biometric success opens a locked app ([biometricUnlocked])
 * but makes no authorization: a biometric is a way in, never a way to change what the lock protects (A11-010).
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
    /**
     * Called after the lock is turned on or off (R15b-005). The recent-documents home widget draws titles and covers, which the lock
     * decides whether to show, so the app container asks the widgets to redraw here. A default keeps callers that do not care unchanged.
     */
    private val onLockChanged: () -> Unit = {},
) : AppLock {
    private val machine = MutableStateFlow(AppLockMachine.Unknown)
    private val current = MutableStateFlow(SecuritySettings.Default)
    private val published = MutableStateFlow<AppLockState>(AppLockState.Unknown)

    /** Serialises writes to the settings and the PIN, so two taps cannot both count as the first wrong PIN. */
    private val writes = Mutex()

    /** The timer that raises the lock while the app is away, so collectors see it without a read. Main thread only. */
    private var awayTimer: Job? = null

    /**
     * The published state, brought up to date on every read of [StateFlow.value].
     *
     * The DocumentsProvider and the automation API read `state.value` while the app is in the background, where no
     * foreground event comes to apply the timeout. Each read applies it first ([AppLockMachine.timedOut]), from the time the
     * app left and the clock, so a reader never sees Open after the timeout has run out. The timer started in
     * [onBackgrounded] does the same for collectors, but a timer can run late while the device sleeps; this read cannot.
     */
    override val state: StateFlow<AppLockState> = CurrentState()

    /** The switches as stored. The screens read these; only this class writes them. */
    val securitySettings: StateFlow<SecuritySettings> = current.asStateFlow()

    /** Reads the stored settings and decides the first state. Called once, at process start. */
    fun start(): Job = scope.launchSafely("applock.start") {
        // A settings file that cannot be read must not read as "no lock": the default has the lock off. It starts locked
        // instead, and a PIN check that later reads the settings and finds no lock set opens it (see [verifyPin]).
        val read = settings.getOrNull()
        var stored = read ?: SecuritySettings.Default
        if (read != null && !stored.lockEnabled && pinRecordPresent()) {
            // A disable that died after clearing the switch and before removing the PIN leaves the lock enforced by its
            // PIN. The switch is set to say so, which is the safe way round, so the Settings switch and the lock agree.
            settings.update { it.copy(lockEnabled = true) }
            stored = settings.get()
        }
        current.value = stored
        val enabled = read == null || stored.lockEnabled || pinRecordPresent()
        machine.update { if (it.known) it else AppLockMachine.coldStart(enabled) }
        publish()
        settings.flow.collect { latest ->
            current.value = latest
            publish()
        }
    }

    /** Whether a strong biometric can be used on this device now. */
    fun canUseBiometric(): Boolean = biometricAvailable()

    /**
     * The app left the foreground. Starts the timeout, if the app is unlocked, and a timer that raises the lock when it
     * runs out, so the lock is up while the app is still away (an `Immediately` timeout raises it at once).
     */
    fun onBackgrounded() {
        transition { AppLockMachine.backgrounded(it, clock.elapsedMillis()) }
        awayTimer?.cancel()
        val since = machine.value.backgroundedAtMillis ?: return
        val left = (since + timeoutMillis() - clock.elapsedMillis()).coerceAtLeast(0L)
        awayTimer = scope.launch {
            delay(left)
            applyTimeout()
        }
    }

    /** The app is in front again. Locks it if it was away for at least the timeout. */
    fun onForegrounded() {
        awayTimer?.cancel()
        awayTimer = null
        transition { AppLockMachine.foregrounded(it, clock.elapsedMillis(), timeoutMillis()) }
    }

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
        val stored = settings.getOrNull() ?: return@withLock PinCheck.Unavailable
        if (!isEnabled(stored)) {
            // The settings read and no PIN is on record: there is no lock. A lock raised because an earlier read failed is
            // taken down, so the person is not kept out of an app with no lock.
            transition { if (it.locked) AppLockMachine.disabled(it) else it }
            return@withLock PinCheck.NotSet
        }
        val waiting = waitRemainingMillis(stored.failedAttempts)
        if (waiting > 0) return@withLock PinCheck.BackingOff(waitMillis = waiting)
        val record = readRecord() ?: return@withLock PinCheck.Unavailable
        val matches = withContext(Dispatchers.Default) { hasher.verify(pin, record) }
        if (matches) {
            settings.update { it.copy(failedAttempts = 0, lockedUntilEpochMillis = 0L) }
            clearWait()
            transition { AppLockMachine.unlocked(it) }
            PinCheck.Accepted(newAuthorization())
        } else {
            val failures = stored.failedAttempts + 1
            val delay = AttemptBackoff.delayAfter(failures)
            // When the counter cannot be saved, the check says it could not be checked, so the person is told to try again rather
            // than shown a wrong PIN that was never counted (A14b-007). The wait is written first, so the delay still applies.
            val saved = settings.tryUpdate { it.copy(failedAttempts = failures, lockedUntilEpochMillis = 0L) }
            if (delay > 0) writeWait(WaitRecord(failures, clock.elapsedMillis(), clock.bootWallMillis(), delay))
            if (!saved) return@withLock PinCheck.Unavailable
            PinCheck.Wrong(
                freeAttemptsLeft = (AttemptBackoff.FREE_ATTEMPTS - failures).coerceAtLeast(0),
                waitMillis = delay,
            )
        }
    }

    /**
     * How much of a wrong-PIN wait is left, in milliseconds; zero when none is running or no lock is set (R12b-005).
     *
     * The lock screen asks this when it opens, so a wait that was running when the process died (or the phone restarted) is
     * counted down at once, instead of being found only when the next PIN is refused unchecked. It is the same measure
     * [verifyPin] applies, so the two never disagree; a wait from an earlier boot starts again at its full length, as there.
     */
    suspend fun remainingWaitMillis(): Long = writes.withLock {
        val stored = settings.getOrNull() ?: return@withLock 0L
        if (!isEnabled(stored)) return@withLock 0L
        waitRemainingMillis(stored.failedAttempts)
    }

    /**
     * Called after the system biometric prompt has succeeded on the lock screen. Unlocks the app and nothing more: it
     * makes no [Authorization], so a biometric cannot turn the lock off, change the PIN or the timeout (A11-010).
     */
    fun biometricUnlocked() {
        transition { AppLockMachine.unlocked(it) }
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
        // A wait left by an earlier lock's wrong PINs must not carry over to this one.
        clearWait()
        // Screenshots are blocked by default once a lock is set up (A11b-008). The person can allow them again in Security.
        settings.update {
            SecuritySettings(
                lockEnabled = true,
                lockTimeout = timeout.name,
                biometricUnlock = biometric && biometricAvailable(),
                blockScreenshots = true,
            )
        }
        transition { AppLockMachine.enabled(it) }
        onLockChanged()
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
        clearWait()
        transition { AppLockMachine.disabled(it) }
        onLockChanged()
        true
    }

    /** Replaces the PIN. Needs an [Authorization] and a valid new PIN; returns false otherwise. */
    suspend fun changePin(authorization: Authorization?, newPin: String): Boolean = writes.withLock {
        if (!isAuthorized(authorization) || !PinPolicy.isValid(newPin)) return@withLock false
        val record = withContext(Dispatchers.Default) { hasher.hash(newPin) }
        secrets.put(PIN_NAME, record.encodeToByteArray())
        settings.update { it.copy(failedAttempts = 0, lockedUntilEpochMillis = 0L) }
        clearWait()
        true
    }

    /**
     * Turns the lock off when the stored PIN cannot be read on this phone, and keeps every document (A11b-007). Clearing the app's
     * data was the only other way past such a PIN, and it deletes the documents. The lock screen asks the person to confirm first.
     *
     * Refused, and nothing changes, while the PIN can be read: a readable PIN is the way to turn the lock off, and a reset must not
     * go around it. The record is read again here, under [writes], so a reset cannot race a PIN change.
     *
     * The PIN record goes first. If it cannot be removed, nothing else changes. The switches go next; if that write is refused, the
     * lock stays on with no PIN and the reset can be tried again. The screenshot choice is kept.
     */
    suspend fun resetUnreadableLock(): Boolean = writes.withLock {
        if (readRecord() != null) return@withLock false
        val removed = try {
            secrets.remove(PIN_NAME)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            false
        }
        if (!removed) return@withLock false
        clearWait()
        val switched = settings.tryUpdate {
            it.copy(lockEnabled = false, biometricUnlock = false, failedAttempts = 0, lockedUntilEpochMillis = 0L)
        }
        if (!switched) return@withLock false
        transition { AppLockMachine.disabled(it) }
        onLockChanged()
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

    /**
     * Writes the machine's state out. Synchronised, because the timer, a background reader and the main thread can all
     * publish, and two interleaved publishes must not leave an older state on top of a newer one.
     */
    private fun publish() = synchronized(published) {
        val now = machine.value
        published.value = when {
            !now.known -> AppLockState.Unknown
            now.locked -> AppLockState.Locked(biometricOffered = current.value.biometricUnlock && biometricAvailable())
            else -> AppLockState.Open
        }
    }

    /** Raises the lock if the app has been away for the timeout. Cheap when it is not away, which is the usual read. */
    private fun applyTimeout() {
        if (machine.value.backgroundedAtMillis == null) return
        transition { AppLockMachine.timedOut(it, clock.elapsedMillis(), timeoutMillis()) }
    }

    /** [published], with the timeout applied before each read of [value] (see [state]). */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private inner class CurrentState : StateFlow<AppLockState> {
        override val value: AppLockState
            get() {
                applyTimeout()
                return published.value
            }

        override val replayCache: List<AppLockState> get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<AppLockState>): Nothing {
            applyTimeout()
            published.collect(collector)
        }
    }

    private fun timeoutMillis(): Long = LockTimeout.fromName(current.value.lockTimeout).millis

    private suspend fun isEnabled(stored: SecuritySettings): Boolean = stored.lockEnabled || pinRecordPresent()

    /**
     * Whether a PIN is on record. Fails closed: a store that cannot be read, but may hold a PIN, counts as holding one, so a
     * damaged file starts the app locked rather than open ([SecretStore.mayContain]).
     */
    private suspend fun pinRecordPresent(): Boolean =
        try {
            secrets.mayContain(PIN_NAME)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            true
        }

    /** The stored hash, or null when it cannot be read (absent, tampered, or the Keystore is unavailable). */
    private suspend fun readRecord(): String? =
        runCatching { secrets.get(PIN_NAME)?.decodeToString() }.getOrNull()

    /**
     * How much of the wrong-PIN wait is left, in milliseconds; zero when none is running.
     *
     * The wait is measured on the monotonic clock, so moving the wall clock cannot shorten it. The monotonic clock
     * restarts at a reboot, so a wait begun in an earlier boot cannot be measured from here: it starts again at its full
     * length in this boot. A wait record that cannot be read, or that belongs to another number of wrong PINs, gets the
     * same treatment. Each of these lengthens the wait and none shortens it, and the attempt count is persisted, so a
     * reboot does not bring the wait back to its first length.
     */
    private suspend fun waitRemainingMillis(failures: Int): Long {
        val full = AttemptBackoff.delayAfter(failures)
        if (full == 0L) return 0L
        val now = clock.elapsedMillis()
        val record = readWait()
        val usable = record != null && record.failures == failures &&
            record.isFromThisBoot(clock.bootWallMillis()) && now >= record.startedAt
        if (record != null && usable) {
            return (record.startedAt + record.waitMillis - now).coerceIn(0L, full)
        }
        writeWait(WaitRecord(failures, now, clock.bootWallMillis(), full))
        return full
    }

    private suspend fun readWait(): WaitRecord? =
        runCatching { secrets.get(WAIT_NAME)?.decodeToString()?.let { WaitRecord.decode(it) } }.getOrNull()

    /** Stores the wait. A failure to store it leaves no record, which the next check treats as a full wait. */
    private suspend fun writeWait(record: WaitRecord) {
        runCatching { secrets.put(WAIT_NAME, record.encode()) }
    }

    private suspend fun clearWait() {
        runCatching { secrets.remove(WAIT_NAME) }
    }

    private fun newAuthorization(): Authorization = Authorization(clock.elapsedMillis() + AUTHORIZATION_MILLIS)

    private fun isAuthorized(authorization: Authorization?): Boolean =
        authorization != null && clock.elapsedMillis() < authorization.expiresAtMillis

    companion object {
        /** The secret-store entry that holds the PIN's hash record. */
        const val PIN_NAME = "app_lock.pin"

        /** The secret-store entry that holds the running wrong-PIN wait. Sealed, so it cannot be edited to end the wait early. */
        const val WAIT_NAME = "app_lock.wait"

        /** How long a PIN or biometric check allows the sensitive changes that follow it. Two minutes. */
        const val AUTHORIZATION_MILLIS = 2 * 60_000L

        /**
         * How far the boot's wall-clock origin may move and still be the same boot: a few seconds of network time
         * correction, not a reboot and not a deliberate change of the clock. A move beyond this restarts the wait at its
         * full length, which is the safe side.
         */
        const val BOOT_TOLERANCE_MILLIS = 5_000L
    }
}

/**
 * A wrong-PIN wait as it is stored: after [failures] wrong PINs it began at [startedAt] on the monotonic clock, in the boot whose
 * wall-clock origin was [bootWall], and lasts [waitMillis].
 */
private class WaitRecord(
    val failures: Int,
    val startedAt: Long,
    val bootWall: Long,
    val waitMillis: Long,
) {
    /** True when the wall clock still puts this boot where the record put it: the monotonic times then mean the same. */
    fun isFromThisBoot(bootWallNow: Long): Boolean =
        kotlin.math.abs(bootWallNow - bootWall) <= AppLockController.BOOT_TOLERANCE_MILLIS

    fun encode(): ByteArray = listOf(failures, startedAt, bootWall, waitMillis).joinToString(",").encodeToByteArray()

    companion object {
        fun decode(text: String): WaitRecord? {
            val parts = text.split(",")
            if (parts.size != 4) return null
            val values = parts.map { it.toLongOrNull() ?: return null }
            return WaitRecord(values[0].toInt(), values[1], values[2], values[3])
        }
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
