// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.feature.applock.api.LockTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "Privacy & security" section in its states, in every variant of the matrix: the lock off, the lock on, and the panels
 * that stand in front of a change (confirming with the PIN, and choosing a new one).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppLockSettingsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun lockOff() {
        screenshot.setContent {
            AppLockSettingsContent(
                state = AppLockSettingsUiState(lockEnabled = false, blockScreenshots = false),
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("app_lock_settings_off")
    }

    @Test
    fun lockOn() {
        screenshot.setContent {
            AppLockSettingsContent(
                state = AppLockSettingsUiState(
                    lockEnabled = true,
                    timeout = LockTimeout.FIVE_MINUTES,
                    biometricOn = true,
                    biometricAvailable = true,
                    blockScreenshots = true,
                ),
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("app_lock_settings_on")
    }

    @Test
    fun confirmTurningOff() {
        screenshot.setContent {
            AppLockSettingsContent(
                state = AppLockSettingsUiState(
                    lockEnabled = true,
                    biometricAvailable = true,
                    panel = SettingsPanel.Verify(SensitiveChange.TurnOff, entry = "12"),
                ),
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("app_lock_settings_confirm")
    }

    @Test
    fun choosePin() {
        screenshot.setContent {
            AppLockSettingsContent(
                state = AppLockSettingsUiState(panel = SettingsPanel.ChoosePin(forChange = false, entry = "8462")),
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("app_lock_settings_choose_pin")
    }

    @Test
    fun confirmAgainAfterMismatch() {
        screenshot.setContent {
            AppLockSettingsContent(
                state = AppLockSettingsUiState(
                    lockEnabled = true,
                    panel = SettingsPanel.ChoosePin(
                        forChange = true,
                        first = "8462",
                        message = PinMessage.Mismatch,
                    ),
                ),
                onAction = {},
                onBiometric = {},
            )
        }
        screenshot.capture("app_lock_settings_mismatch")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
