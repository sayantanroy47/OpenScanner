// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lock screen in each state it can be in, in every variant of the matrix (M1 plan 1.1-11): both themes, the glass tiers,
 * right-to-left, and 200 % text.
 *
 * [LockScreenContent] takes its state as a value, so the screens are photographed without a ViewModel, a lock or a store.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LockScreenScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun lockScreenFresh() {
        screenshot.setContent {
            LockScreenContent(state = LockUiState(), biometricOffered = false, onAction = {}, onBiometric = {})
        }
        screenshot.capture("lock_screen_fresh")
    }

    @Test
    fun lockScreenWithDigits() {
        screenshot.setContent {
            LockScreenContent(state = LockUiState(digits = "1234"), biometricOffered = false, onAction = {}, onBiometric = {})
        }
        screenshot.capture("lock_screen_digits")
    }

    @Test
    fun lockScreenWithBiometric() {
        screenshot.setContent {
            LockScreenContent(state = LockUiState(), biometricOffered = true, onAction = {}, onBiometric = {})
        }
        screenshot.capture("lock_screen_biometric")
    }

    @Test
    fun lockScreenWrongPin() {
        screenshot.setContent {
            LockScreenContent(
                state = LockUiState(digits = "12", message = PinMessage.WrongPin(freeAttemptsLeft = 2)),
                biometricOffered = false,
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("lock_screen_wrong_pin")
    }

    @Test
    fun lockScreenWaiting() {
        screenshot.setContent {
            LockScreenContent(
                state = LockUiState(message = PinMessage.Waiting(seconds = 30)),
                biometricOffered = true,
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("lock_screen_waiting")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
