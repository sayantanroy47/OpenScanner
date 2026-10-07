// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
 */
@RunWith(Parameterized::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class DesignGalleryScreenshotTest(
    private val variant: ThemeVariant,
) {

    private val screenshot = OsScreenshotRule(variant)

    /**
     * Typed [org.junit.rules.TestRule], not `OsScreenshotRule`.
     *
     * JUnit validates the declared return type of a `@Rule` property, so exposing the fixture itself fails
     * with `InvalidTestClassError: The @Rule must return an implementation of MethodRule or TestRule` --
     * which names the property and not the reason. `OsScreenshotRule.rule` is the same `RuleChain`.
     */
    @get:Rule
    val rule: org.junit.rules.TestRule get() = screenshot.rule

    @Test
    fun designGallery() {
        screenshot.setContent { DesignGalleryScreen() }
        screenshot.capture("design_gallery")
    }

    companion object {
        /** Every variant, so the whole matrix is covered by one test method. */
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
