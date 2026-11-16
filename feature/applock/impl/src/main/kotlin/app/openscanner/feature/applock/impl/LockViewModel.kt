// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.security.secrets.PinPolicy
import app.openscanner.feature.applock.api.AppLockState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the lock screen shows: the digits so far (as a count, on screen), and what the last attempt said. */
data class LockUiState(
    val digits: String = "",
    val message: PinMessage? = null,
    val busy: Boolean = false,
    /** The person asked to reset a PIN that cannot be read, and is being asked to confirm (A11b-007). */
    val confirmingReset: Boolean = false,
) {
    /** The keys work while nothing is being checked and no wait is running. */
    val keysEnabled: Boolean get() = !busy && message !is PinMessage.Waiting

    /** Unlock is offered once the entry is a valid length, and only when a check could start. */
    val canSubmit: Boolean get() = keysEnabled && PinPolicy.isValid(digits)

    /** Reset is offered when the stored PIN cannot be read, or a reset just failed, and nothing is being done. */
    val resetOffered: Boolean
        get() = !busy && (message == PinMessage.Unavailable || message == PinMessage.ResetFailed)
}

/** Everything the lock screen can ask for. */
sealed interface LockAction {
    data class Digit(val digit: Char) : LockAction
    data object Delete : LockAction
    data object Submit : LockAction

    /** The system biometric prompt succeeded. */
    data object BiometricSucceeded : LockAction

    /** The person chose Reset lock under a PIN that cannot be read. */
    data object AskReset : LockAction

    /** The person backed out of the reset confirmation. */
    data object CancelReset : LockAction

    /** The person confirmed the reset: the lock is turned off and every document stays. */
    data object ConfirmReset : LockAction
}

/**
 * The lock screen's state: the PIN being typed, and the outcome of each check (FR-SEC-004).
 *
 * It asks [AppLockController] to check the PIN and reports the answer; it never sees the hash. When the lock opens, the
 * entry is cleared, so the next lock starts empty.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class LockViewModel(
    private val lock: AppLockController,
    private val clock: LockClock,
) : ViewModel() {
    private val mutable = MutableStateFlow(LockUiState())
    val state: StateFlow<LockUiState> = mutable.asStateFlow()

    private val countdown = WaitCountdown(viewModelScope, clock) { message ->
        mutable.update { it.copy(message = message) }
    }

    init {
        // Whatever the last lock left behind is gone once the app is open again.
        viewModelScope.launch {
            lock.state.collect { if (it !is AppLockState.Locked) mutable.value = LockUiState() }
        }
        // A wait that was running when the process ended is shown from the start, so the first PIN typed is not refused unchecked
        // and the person sees why the keys are off (R12b-005).
        viewModelScope.launchSafely("applock.wait") {
            val remaining = lock.remainingWaitMillis()
            if (remaining > 0 && mutable.value.message !is PinMessage.Waiting) {
                mutable.update { it.copy(digits = "") }
                countdown.start(clock.elapsedMillis() + remaining)
            }
        }
    }

    fun onAction(action: LockAction) {
        when (action) {
            is LockAction.Digit -> addDigit(action.digit)

            LockAction.Delete -> mutable.update { current ->
                if (!current.keysEnabled) {
                    current
                } else {
                    current.copy(digits = current.digits.dropLast(1), message = current.message.afterEntry())
                }
            }

            LockAction.Submit -> submit()

            LockAction.BiometricSucceeded -> lock.biometricUnlocked()

            LockAction.AskReset -> mutable.update { current -> if (current.resetOffered) current.copy(confirmingReset = true) else current }

            LockAction.CancelReset -> mutable.update { it.copy(confirmingReset = false) }

            LockAction.ConfirmReset -> confirmReset()
        }
    }

    /**
     * Turns the lock off because the PIN cannot be read. The controller refuses the reset while the PIN can be read, so this is the
     * second check; a refusal is reported, and the lock stays as it was.
     */
    private fun confirmReset() {
        val current = mutable.value
        if (!current.confirmingReset || current.busy) return
        mutable.update { it.copy(confirmingReset = false, busy = true) }
        viewModelScope.launchSafely("applock.reset") {
            val reset = try {
                lock.resetUnreadableLock()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                false
            }
            // A reset that works opens the lock, and the entry is cleared with it (see init).
            mutable.update { it.copy(busy = false, message = if (reset) null else PinMessage.ResetFailed) }
        }
    }

    private fun addDigit(digit: Char) {
        mutable.update { current ->
            if (!current.keysEnabled || current.digits.length >= PinPolicy.MAX_LENGTH) {
                current
            } else {
                current.copy(digits = current.digits + digit, message = current.message.afterEntry())
            }
        }
    }

    private fun submit() {
        val current = mutable.value
        if (!current.canSubmit) return
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            // A check that fails outright must not leave the keys disabled for good: it is reported as a PIN that cannot be read.
            val outcome = try {
                lock.verifyPin(current.digits)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                PinCheck.Unavailable
            }
            mutable.update { it.copy(busy = false) }
            when (outcome) {
                is PinCheck.Accepted, PinCheck.NotSet -> {
                    mutable.value = LockUiState()
                }

                is PinCheck.Wrong -> {
                    mutable.update { it.copy(digits = "", message = PinMessage.WrongPin(outcome.freeAttemptsLeft)) }
                    if (outcome.waitMillis > 0) countdown.start(clock.elapsedMillis() + outcome.waitMillis)
                }

                is PinCheck.BackingOff -> {
                    mutable.update { it.copy(digits = "") }
                    countdown.start(clock.elapsedMillis() + outcome.waitMillis)
                }

                PinCheck.Unavailable -> {
                    mutable.update { it.copy(digits = "", message = PinMessage.Unavailable) }
                }
            }
        }
    }

    /** Typing clears an old message, but never a running wait: the countdown owns that line. */
    private fun PinMessage?.afterEntry(): PinMessage? = if (this is PinMessage.Waiting) this else null

    override fun onCleared() {
        countdown.cancel()
        super.onCleared()
    }
}
