// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The collapsed title bar is out of the tree while the big title is in view. An invisible bar still took taps and still spoke
 * its back and action buttons over the title, so it is only composed once the title has scrolled away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollapsedTitleBarTest {
    @get:Rule
    val rule = createComposeRule()

    private fun bar(collapse: Float) {
        rule.setContent {
            // Frosted, so the test does not depend on the blur pass.
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                val glass = rememberGlassState()
                OsCollapsedTitleBar(title = "Library", collapse = { collapse }, glassState = glass)
            }
        }
    }

    @Test
    fun the_bar_is_not_in_the_tree_while_the_big_title_is_in_view() {
        bar(collapse = 0f)

        rule.onNodeWithText("Library").assertDoesNotExist()
    }

    @Test
    fun the_bar_is_shown_once_the_title_has_scrolled_away() {
        bar(collapse = 1f)

        rule.onNodeWithText("Library").assertIsDisplayed()
    }
}
