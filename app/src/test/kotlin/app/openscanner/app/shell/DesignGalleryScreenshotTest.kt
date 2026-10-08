// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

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
 * The design gallery, in every variant of the matrix (M1 plan 1.1-11).
 *
 * The gallery is the right screen to start the screenshot lane with, because it is the one screen whose
 * *purpose* is to be looked at: it draws every token and every component so a reviewer can compare it with
 * the approved `DesignSystem` board. If a screenshot of it is wrong, the screen is not doing its job.
 *
 * The matrix comes from `ThemeVariant.all`: both themes, all three glass tiers, LTR and RTL, and the 200 %
 * font pass. A parameterised runner rather than a loop, so a failure names the variant in the test title
 * instead of leaving one anonymous assertion in a loop of sixteen.
 *
 * ## `ParameterizedRobolectricTestRunner`, not `Parameterized`
 *
 * This is the whole reason the lane works. Plain `org.junit.runners.Parameterized` constructs each test
 * instance and applies its rules **before** Robolectric has built its sandbox, so
 * `RoborazziOptions`'s constructor — which calls `canScreenshot()`, which reads Robolectric's
 * `ConfigurationRegistry.instance` — fails with
 *
 * ```
 * NullPointerException: Cannot invoke "ConfigurationRegistry.getInSandboxClassLoader(Class)"
 *   because "ConfigurationRegistry.instance" is null
 * ```
 *
 * That message points at Roborazzi and at the fixture's module, and both are innocent: an unparameterised
 * test in this same module builds the same `RoborazziOptions` without trouble, and so does a plain
 * `RuntimeEnvironment` probe. The runner was the only difference. Robolectric ships
 * `ParameterizedRobolectricTestRunner` for exactly this, and it sets the sandbox up first.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesignGalleryScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /**
     * Typed [TestRule], not `OsScreenshotRule`.
     *
     * JUnit validates the declared return type of a `@Rule` property, so exposing the fixture itself fails
     * with `InvalidTestClassError: The @Rule must return an implementation of MethodRule or TestRule` --
     * which names the property and not the reason. `OsScreenshotRule.rule` is the same chain.
     */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun designGallery() {
        screenshot.setContent { DesignGalleryScreen() }
        screenshot.capture("design_gallery")
    }

    companion object {
        /** Every variant, so the whole matrix is covered by one test method. */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
