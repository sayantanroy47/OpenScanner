// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.designsystem.theme.ThemeRegistry
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.adaptive.ProvideOsWindowSize
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziRule
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.RuntimeEnvironment

// `createComposeRule` is imported from `junit4.v2` rather than `junit4`: v2 drives composition and
// effects on a `StandardTestDispatcher`, so a screenshot taken after `waitForIdle` shows the resting
// frame rather than one mid-animation. The original's unconfined dispatcher runs an animation to
// completion eagerly, which would make the reduce-motion check in 1.2-05 compare two frames that are
// both already settled.
//
// The note lives here rather than beside the import because ktlint's `import-ordering` rejects a comment
// inside the import list, and it is right to: the block reads as one sorted run or not at all.

/**
 * A screenshot test's rules, already wired for the [ThemeVariant] matrix (1.1-04, 1.1-11).
 *
 * Every visual test needs the same four things: the variant's device configuration, a Compose host,
 * Roborazzi capturing the result, and the app theme applied around the content. Assembling that per
 * test class is how one screen ends up tested in three tiers and another in one, so it is assembled
 * once here.
 *
 * ```kotlin
 * @get:Rule val shot = OsScreenshotRule(variant)
 *
 * @Test fun library() {
 *     shot.setContent { LibraryScreen(state) }
 *     shot.capture("library")
 * }
 * ```
 *
 * [setContent] wraps the content in [OpenScannerTheme] with the variant's mode and tier, provides the
 * variant's layout direction, and draws the paper background behind it, so no screenshot ever
 * compares a transparent pixel against a real one.
 */
class OsScreenshotRule(
    private val variant: ThemeVariant = ThemeVariant.of(),
    /**
     * The window class to take the screenshot at (FR-UX-008), or null for the device default. With a window, the
     * screen is
     * laid out in that window and the shell's window size is provided, so a list-detail layout is drawn as it is on a
     * tablet.
     */
    private val window: TestWindow? = null,
) {
    /** The Compose host. Exposed so a test can drive the semantics tree before capturing. */
    val compose: ComposeContentTestRule = createComposeRule()

    /**
     * Roborazzi's rule, which owns the output path and the capture options.
     *
     * Built **inside [rule]'s statement**, not here, and that is forced rather than stylistic:
     * `RoborazziOptions`'s constructor calls `Roborazzi.canScreenshot()`, which reads Robolectric's
     * `ConfigurationRegistry.instance` — null until the sandbox is up. A `@Rule` property is constructed
     * before that, so building this eagerly fails with
     * `NullPointerException: Cannot invoke "ConfigurationRegistry.getInSandboxClassLoader(Class)" because
     * "ConfigurationRegistry.instance" is null`, thrown from the test class's own constructor.
     */
    private val roborazzi: RoborazziRule by lazy {
        RoborazziRule(
            options = RoborazziRule.Options(
                captureType = RoborazziRule.CaptureType.None,
                outputDirectoryPath = OUTPUT_DIRECTORY,
                roborazziOptions = RoborazziOptions(
                    compareOptions = RoborazziOptions.CompareOptions(changeThreshold = CHANGE_THRESHOLD),
                ),
            ),
        )
    }

    /**
     * Applies the variant's device configuration: night mode, layout direction, and the font scale.
     *
     * Robolectric owns the configuration, so this runs *outside* Roborazzi's own rules — the qualifier
     * has to be set before an activity is created, because changing it afterwards recreates one.
     */
    private val device: TestRule = object : TestRule {
        override fun apply(base: Statement, description: Description): Statement =
            object : Statement() {
                override fun evaluate() {
                    // A screen that prints a time prints it in the machine's zone, so a baseline recorded in one
                    // zone fails in another. Every screenshot is taken in UTC, which is nobody's local time and
                    // therefore the same everywhere.
                    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
                    RuntimeEnvironment.setQualifiers(qualifiers())
                    RuntimeEnvironment.setFontScale(variant.fontScale)
                    base.evaluate()
                }
            }
    }

    /**
     * The rule a test declares, typed [TestRule] because JUnit validates a `@Rule` property's *declared*
     * return type: a property typed `OsScreenshotRule` — this class — fails with `InvalidTestClassError:
     * The @Rule must return an implementation of MethodRule or TestRule`, which names the property and not
     * the reason.
     *
     * The chain is built inside `evaluate`, for the reason given on [roborazzi].
     */
    val rule: TestRule = TestRule { base: Statement, _: Description ->
        object : Statement() {
            override fun evaluate() {
                // The lazy is first *read* here, inside `evaluate`, and that placement is the whole point.
                // Building the chain — even `RuleChain.outerRule(...).around(roborazzi)…` — calls
                // `roborazzi`'s `apply`, which constructs the lazy, and Robolectric's registry is still
                // null at that moment. Reading it inside the statement is the first point at which the
                // sandbox exists.
                RuleChain
                    .outerRule(device)
                    .around(roborazzi)
                    .around(compose)
                    .apply(base, Description.EMPTY)
                    .evaluate()
            }
        }
    }

    /**
     * The Robolectric qualifiers: the variant's, or with a window, its layout and night mode around the window's size.
     */
    private fun qualifiers(): String {
        val window = window ?: return variant.qualifiers
        val layout = if (variant.rtl) "ldrtl" else "ldltr"
        val night = if (variant.dark) "night" else "notnight"
        return "$layout-${window.qualifiers}-$night"
    }

    /** Sets the content for this variant; see the class comment. */
    fun setContent(content: @Composable () -> Unit) {
        compose.setContent {
            OsScreenshotContent(variant) {
                if (window == null) {
                    content()
                } else {
                    ProvideOsWindowSize {
                        // A tabletop is a window whose posture has a horizontal hinge across its middle; Robolectric
                        // has no folding feature, so the hinge is provided here, at half the window's height.
                        val size = LocalOsWindowSize.current
                        val fold = if (window.tabletop) {
                            val hinge = size.heightDp * LocalDensity.current.density / 2f
                            size.copy(isTabletop = true, tabletopHingeBottomPx = hinge)
                        } else {
                            size
                        }
                        CompositionLocalProvider(LocalOsWindowSize provides fold) { content() }
                    }
                }
            }
        }
    }

    /**
     * Captures the current frame.
     *
     * The file path leads with the variant id and ends with [name], so `library_dark_frosted_rtl` and
     * `library_light_full` cannot overwrite each other and a failing diff names the variant that changed.
     *
     * **The directory is written into the path rather than left to Roborazzi's `outputDirectoryPath`.**
     * That option is a *relative* path, and a Gradle `Test` task's working directory is the module — so the
     * first recorded run wrote eighteen PNGs into `app/`, beside the build script, where nothing looks for
     * them and where `git status` would have offered them as untracked files. Naming the directory here
     * removes the dependence on how Roborazzi resolves its context.
     */
    fun capture(name: String) {
        compose.onRoot().captureRoboImage(filePath = "$OUTPUT_DIRECTORY/${variant.id}_$name.png")
        // Every screenshot is checked for accessibility too, unless OPENSCANNER_A11Y=off (a quick local run of one screen).
        if (System.getenv("OPENSCANNER_A11Y") != "off") checkAccessibility(name)
    }

    /**
     * Runs the accessibility checks over the frame just captured ([ScreenAccessibility]): each window's content is handed over
     * with its place in the window, so the contrast checks read the colours that were drawn.
     */
    private fun checkAccessibility(name: String) {
        ScreenAccessibility.check(name, compose, measureContrast = variant.tier == GlassTier.FROSTED, variant = variant.id)
    }

    companion object {
        /**
         * Where the baseline lives, and it is deliberately **not** under `build/`.
         *
         * Roborazzi's own default is `build/screenshots`, and that does not work here: `.gitignore`
         * excludes every `build` directory, and git will not re-include a path whose parent directory is
         * excluded — a `!app/build/screenshots/` rule has no effect because git never descends into
         * `app/build`. So a baseline under `build/` cannot be committed, and `verifyRoborazzi` would
         * compare each new capture against nothing and pass for ever. That is the fourth gate in this
         * phase that would have been silently vacuous, and the only fix is to keep the baseline outside
         * the ignored tree.
         *
         * It sits beside the tests because it is a test fixture: `src/test/screenshots/<variant>_<name>.png`.
         */
        const val OUTPUT_DIRECTORY = "src/test/screenshots"

        /**
         * 0.5 % of pixels may differ before a screenshot fails.
         *
         * Zero is not achievable: Robolectric's text rasteriser is deterministic for one JVM but not
         * across JVM versions, and the anti-aliasing on a shape's edge moves by a pixel between them.
         * The plan's own fidelity check is an eye comparison for exactly this reason (1.2-08); this
         * threshold is the machine half, and it is tight enough to catch a real layout change.
         */
        const val CHANGE_THRESHOLD = 0.005f
    }
}

/**
 * The theme, the layout direction and the paper background a screenshot is drawn on.
 *
 * It is public so a test that already owns a `createComposeRule` — an interaction test that also
 * captures a frame — uses the same wrapper instead of repeating it.
 */
@Composable
fun OsScreenshotContent(
    variant: ThemeVariant,
    glassTier: GlassTier = variant.tier,
    content: @Composable () -> Unit,
) {
    val direction = if (variant.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    OpenScannerTheme(
        themeMode = if (variant.dark) ThemeMode.DARK else ThemeMode.LIGHT,
        themeFamily = ThemeRegistry.QUIET_GLASS,
        glassTier = glassTier,
        forceDark = variant.dark,
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            // **The paper goes in the wrapper, not in each test.** The shell draws it for the real app
            // (1.2-02), so a screenshot test that skipped it would photograph every screen on a flat
            // background the user never sees — and the grain is 3.5–5 % alpha, which is exactly the kind of
            // difference nobody notices in a baseline review. Wrapping here means every screenshot has the
            // same substrate as the app for free.
            //
            // It replaces the plain `background(OsTheme.colors.background)` that used to sit here:
            // `PaperSurface` paints that colour itself and then the grain over it.
            PaperSurface {
                content()
            }
        }
    }
}
