// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.compose.ui.Modifier
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.versions.VersionSettings
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings > Version history in the repo's screenshot matrix (FR-LIB-012). It shows a stored choice that is not the default, so the
 * chip and the toggle that are on are the ones a person set. Baselines are not recorded in this pass: the orchestrator's build records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VersionRetentionSectionScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun versionHistorySettings() {
        val store = TypedSettingsStore(
            MemoryDataStore(VersionSettings(keep = 25, removeOlderThanAgeLimit = true)),
            VersionSettings.Default,
        )
        val factory = TestViewModelFactory(
            VersionRetentionViewModel::class to { VersionRetentionViewModel(store) },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                VersionRetentionSection().Content(Modifier, null)
            }
        }
        screenshot.capture("version_history_settings")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
