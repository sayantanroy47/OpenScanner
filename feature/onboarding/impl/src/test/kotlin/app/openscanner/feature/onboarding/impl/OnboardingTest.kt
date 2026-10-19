// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.impl

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The first-run screens' own rules, and each of the three in every variant of the matrix (M1 1.25-01). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private fun show(state: OnboardingUiState, name: String) {
        screenshot.setContent {
            OnboardingContent(
                state = state,
                onNext = {},
                onAllowCamera = {},
                onSkip = {},
                onScan = {},
                onLookAround = {},
            )
        }
        screenshot.capture(name)
    }

    @Test
    fun privacyPromise() = show(OnboardingUiState(page = 0), "onboarding_privacy")

    @Test
    fun cameraPermission() = show(OnboardingUiState(page = 1), "onboarding_camera")

    @Test
    fun cameraPermissionWhenItIsAlreadyOn() =
        show(OnboardingUiState(page = 1, cameraAllowed = true), "onboarding_camera_on")

    @Test
    fun firstScan() = show(OnboardingUiState(page = 2), "onboarding_first_scan")

    @Test
    fun there_are_at_most_three_screens_and_the_last_is_the_third() {
        assertThat(OnboardingUiState.PAGES).isAtMost(3)
        assertThat(OnboardingUiState(page = 0).isLast).isFalse()
        assertThat(OnboardingUiState(page = 1).isLast).isFalse()
        assertThat(OnboardingUiState(page = 2).isLast).isTrue()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
