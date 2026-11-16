// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.security.secrets.PinPolicy
import app.openscanner.feature.applock.api.LockTimeout
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The lock settings the section shows. */
data class AppLockSettingsUiState(
    val lockEnabled: Boolean = false,
    val timeout: LockTimeout = LockTimeout.ONE_MINUTE,
    val biometricOn: Boolean = false,
    val biometricAvailable: Boolean = false,
    val blockScreenshots: Boolean = false,
    val panel: SettingsPanel = SettingsPanel.None,
)

/** A change to the lock that only the person can make, by proving it is them first (FR-SEC-004). */
sealed interface SensitiveChange {
    data object TurnOff : SensitiveChange
    data object ChangePin : SensitiveChange
    data class SetTimeout(val timeout: LockTimeout) : SensitiveChange
    data class SetBiometric(val on: Boolean) : SensitiveChange
}

/** What the section shows in place of its rows while a decision is in progress. */
sealed interface SettingsPanel {
    /** The rows. */
    data object None : SettingsPanel

    /** Asking for the PIN, or the biometric, before [change] is allowed. */
    data class Verify(
        val change: SensitiveChange,
        val entry: String = "",
        val message: PinMessage? = null,
        val busy: Boolean = false,
    ) : SettingsPanel

    /**
     * Choosing a PIN: a new one when the lock is being turned on, or the replacement when it is being changed. The second
     * entry must match [first]. [authorization] is the proof from the earlier check, for a change.
     */
    data class ChoosePin(
        val forChange: Boolean,
        val first: String? = null,
        val entry: String = "",
        val message: PinMessage? = null,
        val authorization: Authorization? = null,
    ) : SettingsPanel
}

/** Everything the lock section can ask for. */
sealed interface AppLockSettingsAction {
    data class SetLockEnabled(val on: Boolean) : AppLockSettingsAction
    data object ChangePin : AppLockSettingsAction
    data class PickTimeout(val timeout: LockTimeout) : AppLockSettingsAction
    data class SetBiometric(val on: Boolean) : AppLockSettingsAction
    data class SetBlockScreenshots(val on: Boolean) : AppLockSettingsAction
    data class Digit(val digit: Char) : AppLockSettingsAction
    data object Delete : AppLockSettingsAction
    data object Submit : AppLockSettingsAction

    /** The person backed out of the panel. */
    data object CancelPanel : AppLockSettingsAction
}

/**
 * The state and the rules of the "Privacy & security" section (FR-SEC-004, FR-SEC-006).
 *
 * Every change to the lock goes through a [SettingsPanel.Verify] first, which asks for the PIN, and only the PIN (A11-010: a
 * biometric is not offered there). The controller refuses those changes without the proof as well, so the rule holds even if
 * this screen is wrong.
 * Screenshot blocking is not a lock change, and is applied straight away.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AppLockSettingsViewModel(
    private val lock: AppLockController,
    private val clock: LockClock,
) : ViewModel() {
    private val panel = MutableStateFlow<SettingsPanel>(SettingsPanel.None)

    val state: StateFlow<AppLockSettingsUiState> = combine(lock.securitySettings, panel) { settings, current ->
        AppLockSettingsUiState(
            lockEnabled = settings.lockEnabled,
            timeout = LockTimeout.fromName(settings.lockTimeout),
            biometricOn = settings.biometricUnlock,
            biometricAvailable = lock.canUseBiometric(),
            blockScreenshots = settings.blockScreenshots,
            panel = current,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), AppLockSettingsUiState())

    private val countdown = WaitCountdown(viewModelScope, clock) { message ->
        panel.update { current ->
            when (current) {
                is SettingsPanel.Verify -> current.copy(message = message)
                is SettingsPanel.ChoosePin -> current.copy(message = message)
                SettingsPanel.None -> current
            }
        }
    }

    fun onAction(action: AppLockSettingsAction) {
        val settings = lock.securitySettings.value
        when (action) {
            is AppLockSettingsAction.SetLockEnabled -> when {
                action.on && !settings.lockEnabled -> open(SettingsPanel.ChoosePin(forChange = false))
                !action.on && settings.lockEnabled -> open(SettingsPanel.Verify(SensitiveChange.TurnOff))
                else -> Unit
            }

            AppLockSettingsAction.ChangePin -> if (settings.lockEnabled) {
                open(SettingsPanel.Verify(SensitiveChange.ChangePin))
            }

            is AppLockSettingsAction.PickTimeout -> if (action.timeout.name != settings.lockTimeout) {
                open(SettingsPanel.Verify(SensitiveChange.SetTimeout(action.timeout)))
            }

            is AppLockSettingsAction.SetBiometric -> if (action.on != settings.biometricUnlock && lock.canUseBiometric()) {
                open(SettingsPanel.Verify(SensitiveChange.SetBiometric(action.on)))
            }

            is AppLockSettingsAction.SetBlockScreenshots -> viewModelScope.launchSafely("applock.screenshots") {
                lock.setBlockScreenshots(action.on)
            }

            is AppLockSettingsAction.Digit -> addDigit(action.digit)

            AppLockSettingsAction.Delete -> deleteDigit()

            AppLockSettingsAction.Submit -> submit()

            AppLockSettingsAction.CancelPanel -> open(SettingsPanel.None)
        }
    }

    private fun open(next: SettingsPanel) {
        countdown.cancel()
        panel.value = next
    }

    private fun addDigit(digit: Char) {
        panel.update { current ->
            when {
                current is SettingsPanel.Verify && !current.busy && current.canTakeDigit() -> {
                    current.copy(entry = current.entry + digit, message = current.message.afterEntry())
                }

                current is SettingsPanel.ChoosePin && current.canTakeDigit() -> {
                    current.copy(entry = current.entry + digit, message = current.message.afterEntry())
                }

                else -> {
                    current
                }
            }
        }
    }

    private fun deleteDigit() {
        panel.update { current ->
            when (current) {
                is SettingsPanel.Verify -> if (current.busy) current else current.copy(entry = current.entry.dropLast(1))
                is SettingsPanel.ChoosePin -> current.copy(entry = current.entry.dropLast(1))
                SettingsPanel.None -> current
            }
        }
    }

    private fun submit() {
        when (val current = panel.value) {
            is SettingsPanel.Verify -> submitVerify(current)
            is SettingsPanel.ChoosePin -> submitChoice(current)
            SettingsPanel.None -> Unit
        }
    }

    private fun submitVerify(verify: SettingsPanel.Verify) {
        if (verify.busy || !PinPolicy.isValid(verify.entry)) return
        panel.value = verify.copy(busy = true)
        // The change itself runs in this launch too, after the check: a write that throws is reported as a notice, not a crash (A14).
        viewModelScope.launchSafely("applock.verify") {
            // A check that fails outright must not leave the panel busy for good: it is reported as a PIN that cannot be read.
            val outcome = try {
                lock.verifyPin(verify.entry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                PinCheck.Unavailable
            }
            when (outcome) {
                is PinCheck.Accepted -> {
                    open(SettingsPanel.None)
                    carryOut(verify.change, outcome.authorization)
                }

                is PinCheck.Wrong -> {
                    updateVerify { it.copy(entry = "", busy = false, message = PinMessage.WrongPin(outcome.freeAttemptsLeft)) }
                    if (outcome.waitMillis > 0) countdown.start(clock.elapsedMillis() + outcome.waitMillis)
                }

                is PinCheck.BackingOff -> {
                    updateVerify { it.copy(entry = "", busy = false) }
                    countdown.start(clock.elapsedMillis() + outcome.waitMillis)
                }

                // No lock to check against: the change has nothing to protect, so the panel closes and nothing is changed.
                PinCheck.NotSet -> {
                    open(SettingsPanel.None)
                }

                PinCheck.Unavailable -> {
                    updateVerify { it.copy(entry = "", busy = false, message = PinMessage.Unavailable) }
                }
            }
        }
    }

    private fun submitChoice(choice: SettingsPanel.ChoosePin) {
        if (!PinPolicy.isValid(choice.entry)) return
        val first = choice.first
        when {
            first == null -> panel.value = choice.copy(first = choice.entry, entry = "", message = null)
            choice.entry == first -> viewModelScope.launchSafely("applock.pin") { saveChosenPin(choice, first) }
            else -> panel.value = choice.copy(first = null, entry = "", message = PinMessage.Mismatch)
        }
    }

    private suspend fun saveChosenPin(choice: SettingsPanel.ChoosePin, pin: String) {
        val saved = try {
            if (choice.forChange) {
                choice.authorization?.let { lock.changePin(it, pin) } ?: false
            } else {
                lock.enable(pin, LockTimeout.ONE_MINUTE, biometric = false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            false
        }
        when {
            saved -> open(SettingsPanel.None)

            // A change is refused when the check that allowed it has run out. The person proves the old PIN again; they are not told
            // that the PIN cannot be read, which is not the case.
            choice.forChange -> open(SettingsPanel.Verify(SensitiveChange.ChangePin, message = PinMessage.CheckExpired))

            else -> panel.value = choice.copy(first = null, entry = "", message = PinMessage.Unavailable)
        }
    }

    /** Carries out a change, now that the person has proved it is them. */
    private suspend fun carryOut(change: SensitiveChange, authorization: Authorization) {
        when (change) {
            SensitiveChange.TurnOff -> lock.disable(authorization)
            SensitiveChange.ChangePin -> panel.value = SettingsPanel.ChoosePin(forChange = true, authorization = authorization)
            is SensitiveChange.SetTimeout -> lock.setTimeout(authorization, change.timeout)
            is SensitiveChange.SetBiometric -> lock.setBiometric(authorization, change.on)
        }
    }

    private fun updateVerify(transform: (SettingsPanel.Verify) -> SettingsPanel.Verify) {
        panel.update { current -> if (current is SettingsPanel.Verify) transform(current) else current }
    }

    private fun SettingsPanel.Verify.canTakeDigit(): Boolean =
        entry.length < PinPolicy.MAX_LENGTH && message !is PinMessage.Waiting

    private fun SettingsPanel.ChoosePin.canTakeDigit(): Boolean =
        entry.length < PinPolicy.MAX_LENGTH

    /** Typing clears an old message, but never a running wait. */
    private fun PinMessage?.afterEntry(): PinMessage? = if (this is PinMessage.Waiting) this else null

    override fun onCleared() {
        countdown.cancel()
        super.onCleared()
    }

    private companion object {
        const val STOP_AFTER_MILLIS = 5_000L
    }
}
