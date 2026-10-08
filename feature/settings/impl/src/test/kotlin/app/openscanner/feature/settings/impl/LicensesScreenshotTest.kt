// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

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
 * The licences screen in every variant of the matrix (M1 plan 1.1-11, NFR-LEGAL-001).
 *
 * It takes its list as a parameter rather than reading the asset, which is what lets it be photographed
 * here: no asset loading, no `Context`, and a baseline that does not change when a dependency is added to
 * the graph. `LicenseRepositoryTest` covers the parsing.
 *
 * Two states: a list, and the empty case. The empty case is reachable in a build packaged without the
 * bundle, and a screen that renders the wrong thing there is worse than one that renders nothing.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LicensesScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun licensesList() {
        screenshot.setContent {
            LicensesScreen(licenses = ENTRIES, onBack = {})
        }
        screenshot.capture("licenses_list")
    }

    @Test
    fun licensesEmpty() {
        screenshot.setContent { LicensesScreen(licenses = emptyList(), onBack = {}) }
        screenshot.capture("licenses_empty")
    }

    /**
     * Three hand-written entries rather than the real bundle.
     *
     * The bundle has 238 rows, which would make a baseline that changes on every dependency bump and would
     * photograph the first screenful of an alphabetical list rather than the *layout*. These three between
     * them cover what a row can be: one licence, two licences, and one whose licence licensee could not map
     * to an SPDX identifier — the OpenCV case, which is the one a reader most needs to see.
     */
    private companion object {
        /**
         * The matrix. Without this method the runner fails at construction with
         * `No public static parameters method on class ...`, before any test runs — which is a message
         * about the runner's contract and not about the test.
         */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all

        val ENTRIES = listOf(
            LicenseEntry(
                group = "androidx.activity",
                name = "activity",
                version = "1.13.0",
                title = "Activity",
                scmUrl = "https://cs.android.com/androidx/platform/frameworks/support",
                licenses = listOf(
                    License(
                        spdxId = "Apache-2.0",
                        name = "Apache License 2.0",
                        url = "https://www.apache.org/licenses/LICENSE-2.0",
                    ),
                ),
            ),
            LicenseEntry(
                group = "org.jetbrains.kotlin",
                name = "kotlin-stdlib",
                version = "2.4.20",
                title = "Kotlin Stdlib",
                scmUrl = "https://github.com/JetBrains/kotlin",
                licenses = listOf(
                    License(
                        spdxId = "Apache-2.0",
                        name = "Apache License 2.0",
                        url = "https://www.apache.org/licenses/LICENSE-2.0",
                    ),
                ),
            ),
            LicenseEntry(
                group = "org.opencv",
                name = "opencv",
                version = "4.14.0",
                title = "OpenCV",
                scmUrl = "https://github.com/opencv/opencv",
                licenses = listOf(
                    // No SPDX identifier: licensee reported the licence as a URL. The row must still name
                    // it, which is why `License.label` falls back to the reported name.
                    License(
                        spdxId = null,
                        name = "Apache-2.0",
                        url = "https://github.com/opencv/opencv/blob/master/LICENSE",
                    ),
                ),
            ),
            LicenseEntry(
                group = "third_party",
                name = "libjpeg-turbo",
                version = "3.2.0",
                title = "libjpeg-turbo",
                scmUrl = "https://github.com/libjpeg-turbo/libjpeg-turbo",
                licenses = listOf(
                    // A **vendored** native library, and the reason this entry is in the screenshot test:
                    // `licensee` reads the Gradle graph and cannot see a CMake-built dependency, so its
                    // attribution reaches the user only through `tools/licenses/vendored.json`. Rendering
                    // it here is what makes that path visible rather than assumed.
                    License(
                        spdxId = "IJG",
                        name = "Independent JPEG Group License",
                        url = "https://github.com/libjpeg-turbo/libjpeg-turbo/blob/3.2.0/README.ijg",
                    ),
                    License(
                        spdxId = "BSD-3-Clause",
                        name = "BSD 3-Clause \"New\" or \"Revised\" License",
                        url = "https://github.com/libjpeg-turbo/libjpeg-turbo/blob/3.2.0/LICENSE.md",
                    ),
                ),
            ),
        )
    }
}
