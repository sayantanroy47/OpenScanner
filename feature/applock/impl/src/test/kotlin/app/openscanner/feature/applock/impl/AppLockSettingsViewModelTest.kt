// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.feature.applock.api.AppLockState
import app.openscanner.feature.applock.api.LockTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
class AppLockSettingsViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var fixture: LockFixture
    private lateinit var vm: AppLockSettingsViewModel
    private lateinit var observer: Job
    private val observing = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val pin = "846213"
    private val newPin = "554433"

    @Before
    fun setUp() {
        fixture = LockFixture(folder.root)
        runBlocking {
            fixture.lock.start()
            eventually { fixture.lock.state.value !is AppLockState.Unknown }
        }
        vm = AppLockSettingsViewModel(fixture.lock, fixture.clock)
        // The settings state is shared while someone collects it, as it is on screen.
        observer = observing.launch { vm.state.collect { } }
    }

    @After
    fun tearDown() {
        observer.cancel()
        observing.cancel()
        fixture.close()
    }

    private fun state() = vm.state.value

    private fun type(digits: String) = digits.forEach { vm.onAction(AppLockSettingsAction.Digit(it)) }

    /** Turns the lock on through the panel, so the rest of a test starts from a lock that is set up. */
    private fun setUpLock() = runBlocking {
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        type(pin)
        vm.onAction(AppLockSettingsAction.Submit)
        type(pin)
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { fixture.lock.securitySettings.value.lockEnabled }
        eventually { state().lockEnabled }
        // The PIN panel closes a moment after the lock is saved; a test that starts before then sees the old panel.
        eventually { state().panel == SettingsPanel.None }
    }

    /** Opens a verify panel for [action] and proves identity with the PIN; returns once the panel has moved on. */
    private fun verifyWithPin(action: AppLockSettingsAction) = runBlocking {
        vm.onAction(action)
        type(pin)
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { state().panel !is SettingsPanel.Verify }
    }

    @Test
    fun `switching the lock on opens the PIN panel, and the same PIN twice sets it`() {
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        assertEquals(SettingsPanel.ChoosePin(forChange = false), state().panel)
        setUpLock()
        assertEquals(SettingsPanel.None, state().panel)
        assertTrue(state().lockEnabled)
    }

    @Test
    fun `a second entry that does not match starts the choice again`() = runBlocking {
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        type(pin)
        vm.onAction(AppLockSettingsAction.Submit)
        type("111111")
        vm.onAction(AppLockSettingsAction.Submit)
        val panel = state().panel as SettingsPanel.ChoosePin
        assertEquals(null, panel.first)
        assertEquals(PinMessage.Mismatch, panel.message)
        assertFalse(state().lockEnabled)
    }

    @Test
    fun `a PIN shorter than four digits is not accepted`() {
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        type("123")
        vm.onAction(AppLockSettingsAction.Submit)
        assertEquals(SettingsPanel.ChoosePin(forChange = false, entry = "123"), state().panel)
    }

    @Test
    fun `switching the lock on when it is already on does nothing`() {
        setUpLock()
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        assertEquals(SettingsPanel.None, state().panel)
    }

    @Test
    fun `switching the lock off needs the PIN, and a wrong one leaves it on`() = runBlocking {
        setUpLock()
        vm.onAction(AppLockSettingsAction.SetLockEnabled(false))
        assertEquals(SettingsPanel.Verify(SensitiveChange.TurnOff), state().panel)
        type("000000")
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { (state().panel as? SettingsPanel.Verify)?.message == PinMessage.WrongPin(freeAttemptsLeft = 3) }
        assertTrue(state().lockEnabled)
    }

    @Test
    fun `switching the lock off with the right PIN turns it off and removes the PIN`() = runBlocking {
        setUpLock()
        verifyWithPin(AppLockSettingsAction.SetLockEnabled(false))
        eventually { !state().lockEnabled }
        // The switch goes first and the PIN after it (see `AppLockController.disable`), so the panel can show the switch off
        // a moment before the PIN is gone. Wait for the second step rather than checking between the two.
        eventually { !fixture.secrets.contains(AppLockController.PIN_NAME) }
    }

    @Test
    fun `the timeout can only change after the PIN, and then it does`() = runBlocking {
        setUpLock()
        vm.onAction(AppLockSettingsAction.PickTimeout(LockTimeout.FIFTEEN_MINUTES))
        assertEquals(SettingsPanel.Verify(SensitiveChange.SetTimeout(LockTimeout.FIFTEEN_MINUTES)), state().panel)
        assertEquals(LockTimeout.ONE_MINUTE, state().timeout)
        verifyWithPin(AppLockSettingsAction.PickTimeout(LockTimeout.FIFTEEN_MINUTES))
        eventually { state().timeout == LockTimeout.FIFTEEN_MINUTES }
    }

    @Test
    fun `picking the timeout that is already set does nothing`() {
        setUpLock()
        vm.onAction(AppLockSettingsAction.PickTimeout(LockTimeout.ONE_MINUTE))
        assertEquals(SettingsPanel.None, state().panel)
    }

    @Test
    fun `changing the PIN asks for the old one, then takes a new one twice`() = runBlocking {
        setUpLock()
        verifyWithPin(AppLockSettingsAction.ChangePin)
        val choosing = state().panel as SettingsPanel.ChoosePin
        assertTrue(choosing.forChange)
        assertTrue(choosing.authorization != null)
        type(newPin)
        vm.onAction(AppLockSettingsAction.Submit)
        type(newPin)
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { state().panel == SettingsPanel.None }
        fixture.lock.lockNow()
        assertTrue(fixture.lock.verifyPin(newPin) is PinCheck.Accepted)
    }

    @Test
    fun `a change of PIN that runs past its authorization asks for the old PIN again`() = runBlocking {
        setUpLock()
        verifyWithPin(AppLockSettingsAction.ChangePin)
        fixture.clock.advance(AppLockController.AUTHORIZATION_MILLIS + 1)
        type(newPin)
        vm.onAction(AppLockSettingsAction.Submit)
        type(newPin)
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { state().panel == SettingsPanel.Verify(SensitiveChange.ChangePin, message = PinMessage.CheckExpired) }
        assertEquals(SettingsPanel.Verify(SensitiveChange.ChangePin, message = PinMessage.CheckExpired), state().panel)
    }

    @Test
    fun `screenshot blocking takes effect at once and needs no PIN`() = runBlocking {
        setUpLock()
        vm.onAction(AppLockSettingsAction.SetBlockScreenshots(true))
        eventually { state().blockScreenshots }
        assertEquals(SettingsPanel.None, state().panel)
    }

    @Test
    fun `the biometric switch does nothing on a device with no biometric`() {
        setUpLock()
        fixture.biometric = false
        vm.onAction(AppLockSettingsAction.SetBiometric(true))
        assertEquals(SettingsPanel.None, state().panel)
    }

    @Test
    fun `the biometric switch asks for the PIN, and the PIN is the only proof`() = runBlocking {
        setUpLock()
        fixture.biometric = true
        vm.onAction(AppLockSettingsAction.SetBiometric(true))
        assertEquals(SettingsPanel.Verify(SensitiveChange.SetBiometric(true)), state().panel)
        type(pin)
        vm.onAction(AppLockSettingsAction.Submit)
        eventually { state().biometricOn }
    }

    @Test
    fun `cancelling a panel leaves the lock as it was`() {
        setUpLock()
        vm.onAction(AppLockSettingsAction.SetLockEnabled(false))
        type("12")
        vm.onAction(AppLockSettingsAction.CancelPanel)
        assertEquals(SettingsPanel.None, state().panel)
        assertTrue(state().lockEnabled)
    }

    @Test
    fun `typing stops at eight digits and delete takes one away`() {
        vm.onAction(AppLockSettingsAction.SetLockEnabled(true))
        type("1234567890")
        assertEquals("12345678", (state().panel as SettingsPanel.ChoosePin).entry)
        vm.onAction(AppLockSettingsAction.Delete)
        assertEquals("1234567", (state().panel as SettingsPanel.ChoosePin).entry)
    }

    @Test
    fun `five wrong PINs in the panel start a visible wait`() = runBlocking {
        setUpLock()
        vm.onAction(AppLockSettingsAction.SetLockEnabled(false))
        repeat(5) {
            type("000000")
            vm.onAction(AppLockSettingsAction.Submit)
            eventually { (state().panel as? SettingsPanel.Verify)?.busy == false }
        }
        eventually { (state().panel as? SettingsPanel.Verify)?.message == PinMessage.Waiting(seconds = 30) }
        assertTrue(state().lockEnabled)
    }

    @Test
    fun `the settings state reflects the stored switches`() = runBlocking {
        setUpLock()
        fixture.lock.setBlockScreenshots(true)
        eventually { state().blockScreenshots }
        assertTrue(state().lockEnabled)
        assertEquals(LockTimeout.ONE_MINUTE, state().timeout)
    }
}
