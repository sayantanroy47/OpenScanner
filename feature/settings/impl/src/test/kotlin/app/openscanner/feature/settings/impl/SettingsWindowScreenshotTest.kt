// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.SettingsGroupRoute
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.navigation.backStackOf
import app.openscanner.core.navigation.detailPaneMetadata
import app.openscanner.core.navigation.listPaneMetadata
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestWindow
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
 * Settings at the three window classes, in both themes (FR-UX-008).
 *
 * The navigation host and the entries are the ones the settings feature installs (`SettingsEntries`), with fake
 * sections: a section's own content is another feature's screenshot, and this baseline pins the arrangement. On a phone
 * the stack is the list and the sections read as one page. On a wide window the stack is the list with the open section
 * beside it, so the scene draws the list-detail layout the shell draws.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsWindowScreenshotTest(
    private val variant: ThemeVariant,
    private val window: TestWindow,
) {
    private val screenshot = OsScreenshotRule(variant, window)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun settingsListAndOpenSection() {
        val sections = listOf(
            FakeSection("scanning", 10, "Scanning", "Edges, filters and sound"),
            FakeSection("privacy", 20, "Privacy", "Nothing leaves this phone"),
            FakeSection("appearance", 30, "Appearance", "Theme and glass"),
        )
        // A phone never pushes a section: the sections are one page. A wider window opens the first one beside the
        // list.
        val stack = if (window == TestWindow.COMPACT) {
            backStackOf(SettingsRoute)
        } else {
            backStackOf(SettingsRoute, SettingsGroupRoute(groupId = SettingsGroup.SCANNING.name))
        }
        screenshot.setContent {
            OpenScannerNavHost(backStack = stack, installers = listOf(SettingsInstaller(sections)))
        }
        screenshot.capture("settings_list_detail_${window.name.lowercase()}")
    }

    /** The two entries the settings feature installs, over fake sections, so the scene is the one under test. */
    private class SettingsInstaller(private val sections: List<SettingsSection>) : EntryInstaller {
        override fun EntryProviderScope<NavKey>.install() {
            entry<SettingsRoute>(metadata = listPaneMetadata()) {
                SettingsScreen(
                    sections = sections,
                    selectedGroup = SettingsGroup.SCANNING,
                    onOpenGroup = {},
                )
            }
            entry<SettingsGroupRoute>(metadata = detailPaneMetadata()) { route ->
                SettingsGroupScreen(
                    group = settingsGroupNamed(route.groupId) ?: SettingsGroup.SCANNING,
                    sections = sections,
                )
            }
        }
    }

    /** A section with a title, a subtitle and a line of content: enough for the arrangement, nothing else. */
    private class FakeSection(
        override val id: String,
        override val order: Int,
        private val heading: String,
        private val description: String,
    ) : SettingsSection {
        override val group: SettingsGroup get() = SettingsGroup.SCANNING

        @Composable
        override fun title(): String = heading

        @Composable
        override fun subtitle(): String = description

        @Composable
        override fun Content(modifier: Modifier, highlightEntryId: String?) {
            // In the theme's ink, as a real section draws its text: Material's default is black, which is unreadable in dark.
            Text(description, color = OsTheme.colors.ink, modifier = modifier.padding(22.dp))
        }
    }

    companion object {
        /**
         * The full matrix (theme, glass tier, direction, font scale), each variant at every window class (FR-UX-008).
         */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ThemeVariant.all.flatMap { variant ->
            TestWindow.windowClasses.map { window -> arrayOf(variant, window) }
        }
    }
}
