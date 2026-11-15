// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.feature.applock.api.AppLockState
import app.openscanner.feature.applock.api.LockTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * Runs under Robolectric so `Build.VERSION.SDK_INT` is the device's (26 or later). DataStore moves its file into place with
 * `Files.move(REPLACE_EXISTING)` from 26 on, and falls back to `File.renameTo` below it. A plain JVM test sees `SDK_INT` as 0,
 * and `renameTo` cannot replace an existing file on Windows, so the second write of a settings file failed. Conscrypt is off
 * because the fixture seals the PIN with Tink's AES-GCM, which that provider breaks on this JDK (see `SharedPreferencesSecretSourceTest`).
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AppLockControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fixture: LockFixture
    private val lock: AppLockController get() = fixture.lock
    private val clock: FakeLockClock get() = fixture.clock

    private val pin = "846213"
    private val newPin = "554433"

    @Before
    fun setUp() {
        fixture = LockFixture(folder.root)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    /** Starts the controller the way the app does, and waits until the settings have decided the first state. */
    private suspend fun boot(): AppLockController {
        lock.start()
        eventually { lock.state.value !is AppLockState.Unknown }
        return lock
    }

    /** Enables the lock, then waits until the controller has read the switches back, so the next timeout read is current. */
    private suspend fun enableLock(timeout: LockTimeout = LockTimeout.ONE_MINUTE, biometric: Boolean = false) {
        check(lock.enable(pin, timeout, biometric))
        eventually { lock.securitySettings.value.lockEnabled }
    }

    /** A proof of identity, taken the way the settings screen takes it. */
    private suspend fun authorize(): Authorization {
        val check = lock.verifyPin(pin)
        check(check is PinCheck.Accepted) { "expected the PIN to be accepted, got $check" }
        return check.authorization
    }

    @Test
    fun `the state is unknown until the settings have been read`() = runBlocking {
        assertEquals(AppLockState.Unknown, lock.state.value)
        boot()
        assertFalse(lock.state.value is AppLockState.Unknown)
    }

    @Test
    fun `with no lock set up the app opens at once`() = runBlocking {
        boot()
        assertEquals(AppLockState.Open, lock.state.value)
    }

    @Test
    fun `enabling the lock with a valid PIN keeps the person in the app and seals the PIN`() = runBlocking {
        boot()
        assertTrue(lock.enable(pin, LockTimeout.FIVE_MINUTES, biometric = false))
        assertEquals(AppLockState.Open, lock.state.value)
        assertTrue(fixture.secrets.contains(AppLockController.PIN_NAME))
        assertTrue(fixture.settings.get().lockEnabled)
        assertEquals("FIVE_MINUTES", fixture.settings.get().lockTimeout)
        // The digits are not anywhere on disk, in the switches file or the secret file.
        folder.root.walkTopDown().filter { it.isFile }.forEach { file ->
            assertFalse("the PIN is in ${file.name}", file.readText().contains(pin))
        }
    }

    @Test
    fun `an invalid PIN is refused and nothing changes`() = runBlocking {
        boot()
        listOf("", "123", "123456789", "12a4").forEach { assertFalse(lock.enable(it, LockTimeout.ONE_MINUTE, false)) }
        assertFalse(fixture.settings.get().lockEnabled)
        assertFalse(fixture.secrets.contains(AppLockController.PIN_NAME))
    }

    @Test
    fun `a second enable is refused, and the first PIN still works`() = runBlocking {
        boot()
        enableLock()
        assertFalse(lock.enable(newPin, LockTimeout.ONE_HOUR, biometric = false))
        assertTrue(lock.verifyPin(pin) is PinCheck.Accepted)
    }

    @Test
    fun `a restart with a lock set up starts locked`() = runBlocking {
        boot()
        enableLock()
        fixture.restart()
        boot()
        assertEquals(AppLockState.Locked(biometricOffered = false), lock.state.value)
    }

    @Test
    fun `a locked start offers the biometric only when it is switched on and the device has one`() = runBlocking {
        boot()
        fixture.biometric = true
        enableLock(biometric = true)
        fixture.restart()
        boot()
        assertEquals(AppLockState.Locked(biometricOffered = true), lock.state.value)

        fixture.biometric = false
        fixture.restart()
        boot()
        assertEquals(AppLockState.Locked(biometricOffered = false), lock.state.value)
    }

    @Test
    fun `a PIN on disk keeps the lock on even if its switch was lost`() = runBlocking {
        boot()
        enableLock()
        fixture.settings.set(fixture.settings.get().copy(lockEnabled = false))
        fixture.restart()
        boot()
        assertTrue(lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `coming back after the timeout locks the app`() = runBlocking {
        boot()
        enableLock(LockTimeout.ONE_MINUTE)
        lock.onBackgrounded()
        clock.advance(60_001)
        lock.onForegrounded()
        eventually { lock.state.value is AppLockState.Locked }
    }

    @Test
    fun `coming back within the timeout keeps the app open`() = runBlocking {
        boot()
        enableLock(LockTimeout.ONE_MINUTE)
        lock.onBackgrounded()
        clock.advance(59_000)
        lock.onForegrounded()
        assertEquals(AppLockState.Open, lock.state.value)
    }

    @Test
    fun `the lock comes up while the app is still away, once the timeout has run out`() = runBlocking {
        boot()
        enableLock(LockTimeout.ONE_MINUTE)
        lock.onBackgrounded()
        clock.advance(59_000)
        assertEquals(AppLockState.Open, lock.state.value)
        clock.advance(2_000)
        // No return to the app: a background reader such as the DocumentsProvider must already see the lock.
        assertTrue(lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `an immediate timeout locks as soon as the app leaves`() = runBlocking {
        boot()
        enableLock(LockTimeout.IMMEDIATELY)
        lock.onBackgrounded()
        assertTrue(lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `an immediate timeout locks on every return`() = runBlocking {
        boot()
        enableLock(LockTimeout.IMMEDIATELY)
        lock.onBackgrounded()
        lock.onForegrounded()
        eventually { lock.state.value is AppLockState.Locked }
    }

    @Test
    fun `lock now locks an enabled lock and does nothing without one`() = runBlocking {
        boot()
        lock.lockNow()
        assertEquals(AppLockState.Open, lock.state.value)
        enableLock()
        lock.lockNow()
        assertTrue(lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `the right PIN opens a locked app`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        val outcome = lock.verifyPin(pin)
        assertTrue(outcome is PinCheck.Accepted)
        assertEquals(AppLockState.Open, lock.state.value)
    }

    @Test
    fun `a wrong PIN is counted, and the first four are free`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        val first = lock.verifyPin(newPin)
        assertEquals(PinCheck.Wrong(freeAttemptsLeft = 3, waitMillis = 0L), first)
        assertTrue(lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `the fifth wrong PIN starts a thirty-second wait`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(4) { lock.verifyPin(newPin) }
        assertEquals(PinCheck.Wrong(freeAttemptsLeft = 0, waitMillis = 30_000L), lock.verifyPin(newPin))
    }

    @Test
    fun `during a wait even the right PIN is not checked`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(5) { lock.verifyPin(newPin) }
        assertEquals(PinCheck.BackingOff(waitMillis = 30_000L), lock.verifyPin(pin))
    }

    @Test
    fun `moving the wall clock forward does not end a wait`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(5) { lock.verifyPin(newPin) }
        // The person sets the phone's clock a minute ahead: the wait is on the monotonic clock, so it still applies.
        clock.wall += 60_000
        assertEquals(PinCheck.BackingOff(waitMillis = 30_000L), lock.verifyPin(pin))
    }

    @Test
    fun `when the wait has passed the right PIN is accepted again`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(5) { lock.verifyPin(newPin) }
        clock.advance(30_000)
        assertTrue(lock.verifyPin(pin) is PinCheck.Accepted)
    }

    @Test
    fun `a wait survives a restart, so closing the app does not reset it`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(5) { lock.verifyPin(newPin) }
        fixture.restart()
        boot()
        assertTrue(lock.verifyPin(pin) is PinCheck.BackingOff)
    }

    @Test
    fun `the wait left is reported after a restart, and none is reported without one`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        assertEquals(0L, lock.remainingWaitMillis())
        repeat(5) { lock.verifyPin(newPin) }
        clock.advance(10_000)
        fixture.restart()
        boot()
        // R12b-005: the lock screen opened after the restart counts down the 20 s that are left, the same wait a PIN check applies.
        assertEquals(20_000L, lock.remainingWaitMillis())
        assertEquals(PinCheck.BackingOff(waitMillis = 20_000L), lock.verifyPin(pin))
        clock.advance(20_000)
        assertEquals(0L, lock.remainingWaitMillis())
    }

    @Test
    fun `a right PIN resets the count of wrong ones`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        repeat(3) { lock.verifyPin(newPin) }
        assertTrue(lock.verifyPin(pin) is PinCheck.Accepted)
        lock.lockNow()
        assertEquals(PinCheck.Wrong(freeAttemptsLeft = 3, waitMillis = 0L), lock.verifyPin(newPin))
    }

    @Test
    fun `checking a PIN with no lock set up says so`() = runBlocking {
        boot()
        assertEquals(PinCheck.NotSet, lock.verifyPin(pin))
    }

    @Test
    fun `a PIN record that cannot be read is reported as unavailable, not as a wrong PIN`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        // Someone edited the sealed file: the entry no longer authenticates.
        File(folder.root, "secrets.json").writeText("{\"${AppLockController.PIN_NAME}\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}")
        assertEquals(PinCheck.Unavailable, lock.verifyPin(pin))
    }

    @Test
    fun `turning the lock off needs an authorization`() = runBlocking {
        boot()
        enableLock()
        assertFalse(lock.disable(null))
        assertTrue(fixture.settings.get().lockEnabled)
    }

    @Test
    fun `turning the lock off with an authorization removes the lock and the PIN`() = runBlocking {
        boot()
        enableLock()
        assertTrue(lock.disable(authorize()))
        assertFalse(fixture.settings.get().lockEnabled)
        assertFalse(fixture.secrets.contains(AppLockController.PIN_NAME))
        assertEquals(AppLockState.Open, lock.state.value)
        assertEquals(PinCheck.NotSet, lock.verifyPin(pin))
    }

    @Test
    fun `turning the lock off forgets a wrong-PIN wait that is running`() = runBlocking {
        boot()
        enableLock()
        // The proof is taken before the wrong PINs: a PIN check is refused during the wait, and a biometric is not proof.
        val auth = authorize()
        lock.lockNow()
        repeat(5) { lock.verifyPin(newPin) }
        assertTrue(fixture.secrets.contains(AppLockController.WAIT_NAME))
        assertTrue(lock.disable(auth))
        assertFalse(fixture.secrets.contains(AppLockController.WAIT_NAME))
    }

    @Test
    fun `an authorization lasts two minutes and then expires`() = runBlocking {
        boot()
        enableLock()
        val auth = authorize()
        clock.advance(119_999)
        assertTrue(lock.setTimeout(auth, LockTimeout.FIVE_MINUTES))
        clock.advance(2)
        assertFalse(lock.setTimeout(auth, LockTimeout.ONE_HOUR))
        assertFalse(lock.disable(auth))
    }

    @Test
    fun `changing the PIN needs an authorization and a valid new PIN`() = runBlocking {
        boot()
        enableLock()
        assertFalse(lock.changePin(null, newPin))
        val auth = authorize()
        assertFalse(lock.changePin(auth, "12"))
        assertTrue(lock.changePin(auth, newPin))
        lock.lockNow()
        assertEquals(PinCheck.Wrong(freeAttemptsLeft = 3, waitMillis = 0L), lock.verifyPin(pin))
        assertTrue(lock.verifyPin(newPin) is PinCheck.Accepted)
    }

    @Test
    fun `changing the PIN clears the wrong-PIN count`() = runBlocking {
        boot()
        enableLock()
        // The proof is taken before the wrong PINs: a PIN check would clear the count by itself and hide a changePin that
        // forgot to. The old PIN is then wrong, and with the count cleared it is the first wrong try.
        val auth = authorize()
        lock.lockNow()
        repeat(3) { lock.verifyPin(newPin) }
        assertTrue(lock.changePin(auth, newPin))
        lock.lockNow()
        assertEquals(PinCheck.Wrong(freeAttemptsLeft = 3, waitMillis = 0L), lock.verifyPin(pin))
    }

    @Test
    fun `the timeout needs an authorization, and the new one is kept`() = runBlocking {
        boot()
        enableLock()
        assertFalse(lock.setTimeout(null, LockTimeout.FIVE_MINUTES))
        assertEquals("ONE_MINUTE", fixture.settings.get().lockTimeout)
        assertTrue(lock.setTimeout(authorize(), LockTimeout.FIVE_MINUTES))
        assertEquals("FIVE_MINUTES", fixture.settings.get().lockTimeout)
    }

    @Test
    fun `the biometric unlock needs an authorization and a biometric on the device`() = runBlocking {
        boot()
        enableLock()
        fixture.biometric = false
        assertFalse(lock.setBiometric(authorize(), on = true))
        fixture.biometric = true
        assertFalse(lock.setBiometric(null, on = true))
        assertTrue(lock.setBiometric(authorize(), on = true))
        assertTrue(fixture.settings.get().biometricUnlock)
        assertTrue(lock.setBiometric(authorize(), on = false))
        assertFalse(fixture.settings.get().biometricUnlock)
    }

    @Test
    fun `a biometric success unlocks a locked app and authorizes nothing`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        lock.biometricUnlocked()
        assertEquals(AppLockState.Open, lock.state.value)
        assertTrue(fixture.settings.get().lockEnabled)
        // Turning the lock off still needs the PIN, even straight after a biometric unlock (A11-010).
        assertFalse(lock.disable(null))
        assertTrue(fixture.settings.get().lockEnabled)
        assertTrue(lock.disable(authorize()))
    }

    @Test
    fun `screenshot blocking changes without an authorization`() = runBlocking {
        boot()
        lock.setBlockScreenshots(true)
        assertTrue(fixture.settings.get().blockScreenshots)
        enableLock()
        assertTrue(fixture.settings.get().blockScreenshots)
    }

    @Test
    fun `enabling the lock does not turn the biometric on unless it was asked for`() = runBlocking {
        boot()
        fixture.biometric = true
        enableLock(biometric = false)
        assertFalse(fixture.settings.get().biometricUnlock)
    }

    @Test
    fun `a lock whose biometric was asked for but has no biometric on the device stays PIN-only`() = runBlocking {
        boot()
        fixture.biometric = false
        enableLock(biometric = true)
        assertFalse(fixture.settings.get().biometricUnlock)
    }

    @Test
    fun `setting up the lock blocks screenshots, even when they were allowed before`() = runBlocking {
        boot()
        lock.setBlockScreenshots(false)
        enableLock()
        assertTrue(fixture.settings.get().blockScreenshots)
        // The person can still allow them afterwards.
        lock.setBlockScreenshots(false)
        assertFalse(fixture.settings.get().blockScreenshots)
    }

    @Test
    fun `a reset is refused while the PIN can be read, and nothing changes`() = runBlocking {
        boot()
        enableLock()
        lock.lockNow()
        assertFalse(lock.resetUnreadableLock())
        assertTrue(lock.state.value is AppLockState.Locked)
        assertTrue(fixture.settings.get().lockEnabled)
        assertTrue(fixture.secrets.contains(AppLockController.PIN_NAME))
        assertTrue(lock.verifyPin(pin) is PinCheck.Accepted)
    }

    @Test
    fun `a PIN record that cannot be read is reset, the app opens, and a new PIN can be set`() = runBlocking {
        boot()
        fixture.biometric = true
        enableLock(biometric = true)
        lock.setBlockScreenshots(true)
        lock.lockNow()
        File(folder.root, "secrets.json").writeText("{\"${AppLockController.PIN_NAME}\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}")
        assertEquals(PinCheck.Unavailable, lock.verifyPin(pin))

        assertTrue(lock.resetUnreadableLock())
        assertEquals(AppLockState.Open, lock.state.value)
        assertFalse(fixture.settings.get().lockEnabled)
        assertFalse(fixture.settings.get().biometricUnlock)
        assertFalse(fixture.secrets.contains(AppLockController.PIN_NAME))
        // The screenshot choice is the person's, and survives the reset.
        assertTrue(fixture.settings.get().blockScreenshots)
        assertEquals(PinCheck.NotSet, lock.verifyPin(pin))

        assertTrue(lock.enable(newPin, LockTimeout.ONE_MINUTE, biometric = false))
        assertTrue(lock.verifyPin(newPin) is PinCheck.Accepted)
    }

    @Test
    fun `a reset asked for again after it worked is harmless and leaves the lock off`() = runBlocking {
        boot()
        enableLock()
        File(folder.root, "secrets.json").writeText("{\"${AppLockController.PIN_NAME}\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}")
        assertTrue(lock.resetUnreadableLock())
        assertTrue(lock.resetUnreadableLock())
        assertFalse(fixture.settings.get().lockEnabled)
        assertEquals(AppLockState.Open, lock.state.value)
    }
}
