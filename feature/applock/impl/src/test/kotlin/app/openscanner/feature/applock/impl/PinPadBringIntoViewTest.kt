// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The PIN keypad is brought into view when it appears. A PIN panel can open at the foot of a long page, where the keypad's last row was
 * under the navigation bar until the page was scrolled by hand (DT5-B7-02). Before the fix the pad stayed where the page left it, below
 * the bottom of the window.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PinPadBringIntoViewTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `the whole keypad is in view when it appears at the foot of a long page`() {
        rule.setContent {
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                Box(Modifier.testTag(VIEWPORT).size(width = 400.dp, height = 600.dp)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        // The rows above the PIN card, so the pad starts well below the bottom of the window.
                        Spacer(Modifier.height(1_200.dp))
                        PinPad(onDigit = {}, onDelete = {})
                    }
                }
            }
        }
        rule.waitForIdle()

        val window = rule.onNodeWithTag(VIEWPORT).getBoundsInRoot()
        val zeroKey = rule.onNodeWithText("0").getBoundsInRoot()
        assertTrue("the 0 key ends at ${zeroKey.bottom}, below the window's ${window.bottom}", zeroKey.bottom <= window.bottom)
    }

    @Test
    fun `the button under the keypad is in view with it`() {
        // DT6-A7: the keypad was in view but Next, a row of its own under it, was below the navigation bar.
        rule.setContent {
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                Box(Modifier.testTag(VIEWPORT).size(width = 400.dp, height = 600.dp)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Spacer(Modifier.height(1_200.dp))
                        PinPad(onDigit = {}, onDelete = {}, below = { Box(Modifier.testTag(ACTION).size(width = 200.dp, height = 56.dp)) })
                        // What follows the panel on the page (Cancel, the rows after it).
                        Spacer(Modifier.height(300.dp))
                    }
                }
            }
        }
        rule.waitForIdle()

        val window = rule.onNodeWithTag(VIEWPORT).getBoundsInRoot()
        val action = rule.onNodeWithTag(ACTION).getBoundsInRoot()
        val oneKey = rule.onNodeWithText("1").getBoundsInRoot()
        assertTrue("the button ends at ${action.bottom}, below the window's ${window.bottom}", action.bottom <= window.bottom)
        assertTrue("the 1 key starts at ${oneKey.top}, above the window's ${window.top}", oneKey.top >= window.top)
    }

    private companion object {
        const val VIEWPORT = "pin_pad_viewport"
        const val ACTION = "pin_pad_action"
    }
}
