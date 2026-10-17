// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.ui.Modifier
import app.openscanner.core.datastore.naming.NamingSettings
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * The Naming section in the matrix (M1 2.3-01): the default, a custom template, a template with a problem, and a template that
 * names nothing for the example. The section is drawn from [NamingSettingsContent] over a state, so no store is needed here.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NamingSectionScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private fun section(state: NamingSettingsState) {
        screenshot.setContent {
            NamingSettingsContent(
                state = state,
                onAction = {},
                title = NamingSection().title(),
                modifier = Modifier,
            )
        }
    }

    private fun stateOf(saved: NamingSettings = NamingSettings.Default, draft: String? = null) =
        NamingEditor.state(saved, draft, Locale.UK)

    @Test
    fun namingDefault() {
        section(stateOf())
        screenshot.capture("naming_default")
    }

    @Test
    fun namingCustomTemplate() {
        section(stateOf(saved = NamingSettings(template = "{issuer} {date:yyyy}")))
        screenshot.capture("naming_custom")
    }

    @Test
    fun namingWithAProblem() {
        section(stateOf(draft = "{date} {nonsense}"))
        screenshot.capture("naming_problem")
    }

    @Test
    fun namingThatNamesNothingForTheExample() {
        section(stateOf(draft = "{type}"))
        screenshot.capture("naming_no_name")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
