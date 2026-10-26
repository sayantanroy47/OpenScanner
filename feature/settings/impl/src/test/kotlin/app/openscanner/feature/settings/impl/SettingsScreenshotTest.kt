// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Settings screen in every variant of the matrix (M1 plan 1.1-11).
 *
 * [SettingsScreen] takes a plain `List<SettingsSection>`, which makes it the first screen that can be
 * photographed without a database, a container or a fake repository: the test supplies its own sections.
 * That is the same property ADR-0014 wanted from the seam — a screen that renders whatever it is handed —
 * and it is why this is the second screen to get a baseline rather than one of the harder ones.
 *
 * The sections here are **not** the app's real ones. A screenshot's job is to pin the *screen's* layout,
 * and the real sections come from `AppContainer`; using stand-ins keeps the baseline stable when an
 * unrelated section changes its wording.
 *
 * **The real list is covered by `SettingsSectionsTest` in the `app` module**, which renders every contributed
 * section through the real ViewModel factory. It is there rather than here because `checkModuleGraph` forbids
 * a `feature-impl` from reaching another feature's impl — and `settingsSectionsOf` lives in the composition
 * root precisely because it names all of them. This KDoc previously claimed a
 * "`SettingsSectionsPlaceholderTest` below" covered it; that class never existed, so nothing rendered the
 * app's real sections until 1.2-07 needed it to.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun settingsWithSections() {
        screenshot.setContent {
            SettingsScreen(
                sections = listOf(
                    StubSection(id = "appearance", order = 100, title = "Appearance", subtitle = "Theme and motion"),
                    StubSection(id = "privacy", order = 200, title = "Privacy", subtitle = "What leaves the device"),
                    StubSection(id = "about", order = 300, title = "About", subtitle = null),
                ),
            )
        }
        screenshot.capture("settings_sections")
    }

    @Test
    fun settingsWithNoSections() {
        // The empty case is worth its own baseline: the shell always contributes at least one section, so
        // if this ever renders in the app something has gone wrong upstream, and a screenshot is how that
        // would be noticed rather than reasoned about.
        screenshot.setContent { SettingsScreen(sections = emptyList()) }
        screenshot.capture("settings_empty")
    }

    /**
     * A section with no behaviour, so the baseline depends only on how the screen lays sections out.
     *
     * Its content is drawn from the theme rather than given literal colours, which is what the layering
     * rule requires of anything outside `core:designsystem` — including a test.
     */
    private class StubSection(
        override val id: String,
        override val order: Int,
        private val title: String,
        private val subtitle: String?,
    ) : SettingsSection {
        override val group: SettingsGroup get() = SettingsGroup.LOOK

        @Composable
        override fun title(): String = title

        @Composable
        override fun subtitle(): String? = subtitle

        @Composable
        override fun Content(modifier: Modifier, highlightEntryId: String?) {
            Column(modifier.fillMaxWidth()) {
                Text(
                    text = "A row in $id",
                    color = OsTheme.colors.ink,
                )
                Text(
                    text = "A second row, so the section has some height",
                    color = OsTheme.colors.inkMuted,
                )
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
