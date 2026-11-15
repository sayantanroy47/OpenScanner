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

/** Robolectric, for the same DataStore reason as [AppLockControllerTest]: the second write must take the API 26 move. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LockViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var fixture: LockFixture
    private val pin = "846213"

    @Before
    fun setUp() {
        fixture = LockFixture(folder.root)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    /** A set-up lock that is up, with the ViewModel the lock screen would hold. */
    private suspend fun lockedScreen(): LockViewModel {
        val lock = fixture.lock
        lock.start()
        eventually { lock.state.value !is AppLockState.Unknown }
        check(lock.enable(pin, LockTimeout.ONE_MINUTE, biometric = false))
        eventually { lock.securitySettings.value.lockEnabled }
        lock.lockNow()
        eventually { lock.state.value is AppLockState.Locked }
        return LockViewModel(lock, fixture.clock)
    }

    private fun LockViewModel.type(digits: String) = digits.forEach { onAction(LockAction.Digit(it)) }

    @Test
    fun `digits are added and delete takes the last one away`() = runBlocking {
        val vm = lockedScreen()
        vm.type("1234")
        assertEquals("1234", vm.state.value.digits)
        vm.onAction(LockAction.Delete)
        assertEquals("123", vm.state.value.digits)
    }

    @Test
    fun `no more than eight digits are taken`() = runBlocking {
        val vm = lockedScreen()
        vm.type("123456789012")
        assertEquals("12345678", vm.state.value.digits)
    }

    @Test
    fun `unlock is offered only for a valid length, and a short entry does nothing`() = runBlocking {
        val vm = lockedScreen()
        vm.type("123")
        assertFalse(vm.state.value.canSubmit)
        vm.onAction(LockAction.Submit)
        assertEquals("123", vm.state.value.digits)
        assertTrue(fixture.lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `the right PIN opens the lock and clears the entry`() = runBlocking {
        val vm = lockedScreen()
        vm.type(pin)
        vm.onAction(LockAction.Submit)
        eventually { fixture.lock.state.value == AppLockState.Open }
        eventually { vm.state.value.digits.isEmpty() }
    }

    @Test
    fun `a wrong PIN clears the entry and says how many tries are left`() = runBlocking {
        val vm = lockedScreen()
        vm.type("000000")
        vm.onAction(LockAction.Submit)
        eventually { vm.state.value.message == PinMessage.WrongPin(freeAttemptsLeft = 3) }
        assertEquals("", vm.state.value.digits)
        assertTrue(fixture.lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `after five wrong PINs the keys wait, and the wait counts down on the clock`() = runBlocking {
        val vm = lockedScreen()
        repeat(5) {
            vm.type("000000")
            vm.onAction(LockAction.Submit)
            // Each attempt waits for the last to finish before the next, as a person would.
            eventually { !vm.state.value.busy }
        }
        eventually { vm.state.value.message == PinMessage.Waiting(seconds = 30) }
        assertFalse(vm.state.value.keysEnabled)
        vm.type(pin)
        assertEquals("", vm.state.value.digits)

        fixture.clock.advance(30_000)
        eventually { vm.state.value.message == null }
        assertTrue(vm.state.value.keysEnabled)
    }

    @Test
    fun `a biometric success opens the lock`() = runBlocking {
        val vm = lockedScreen()
        vm.onAction(LockAction.BiometricSucceeded)
        eventually { fixture.lock.state.value == AppLockState.Open }
    }

    @Test
    fun `reset is not offered, and cannot be asked for, while the PIN can be read`() = runBlocking {
        val vm = lockedScreen()
        vm.type("000000")
        vm.onAction(LockAction.Submit)
        eventually { vm.state.value.message == PinMessage.WrongPin(freeAttemptsLeft = 3) }
        assertFalse(vm.state.value.resetOffered)
        vm.onAction(LockAction.AskReset)
        assertFalse(vm.state.value.confirmingReset)
        assertTrue(fixture.lock.state.value is AppLockState.Locked)
    }

    @Test
    fun `an unreadable PIN offers reset, which waits for confirmation and then opens the lock`() = runBlocking {
        val vm = lockedScreen()
        java.io.File(folder.root, "secrets.json")
            .writeText("{\"${AppLockController.PIN_NAME}\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}")
        vm.type(pin)
        vm.onAction(LockAction.Submit)
        eventually { vm.state.value.message == PinMessage.Unavailable }
        assertTrue(vm.state.value.resetOffered)

        vm.onAction(LockAction.AskReset)
        assertTrue(vm.state.value.confirmingReset)
        vm.onAction(LockAction.CancelReset)
        assertFalse(vm.state.value.confirmingReset)
        assertTrue(fixture.lock.state.value is AppLockState.Locked)

        vm.onAction(LockAction.AskReset)
        vm.onAction(LockAction.ConfirmReset)
        eventually { fixture.lock.state.value == AppLockState.Open }
    }

    @Test
    fun `a lock screen opened during a running wait counts it down at once`() = runBlocking {
        val first = lockedScreen()
        repeat(5) {
            first.type("000000")
            first.onAction(LockAction.Submit)
            eventually { !first.state.value.busy }
        }
        // The process dies during the wait; the next lock screen starts fresh (R12b-005).
        fixture.restart()
        val lock = fixture.lock
        lock.start()
        eventually { lock.state.value is AppLockState.Locked }
        val vm = LockViewModel(lock, fixture.clock)
        eventually { vm.state.value.message == PinMessage.Waiting(seconds = 30) }
        assertFalse(vm.state.value.keysEnabled)

        fixture.clock.advance(30_000)
        eventually { vm.state.value.message == null }
        assertTrue(vm.state.value.keysEnabled)
    }
}
