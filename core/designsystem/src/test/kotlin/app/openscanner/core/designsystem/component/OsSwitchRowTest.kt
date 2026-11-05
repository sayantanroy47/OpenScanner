// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The settings switch row is one switch for TalkBack: the row carries the switch's state and a tap asks for the opposite. A
 * disabled row is not a control. Before the fix the row merged into a button, so the state was never spoken.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OsSwitchRowTest {
    @get:Rule
    val rule = createComposeRule()

    private fun row(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
        rule.setContent {
            // Frosted, so the test does not depend on the blur pass.
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                OsSwitchRow(title = "Back up", checked = checked, onCheckedChange = onChange, enabled = enabled)
            }
        }
    }

    @Test
    fun `the row reports its on state as one switch`() {
        row(checked = true) {}

        rule.onNode(isToggleable()).assertIsOn()
    }

    @Test
    fun `a tap asks for the opposite state`() {
        var asked: Boolean? = null
        row(checked = false) { asked = it }

        rule.onNode(isToggleable()).performClick()

        assertEquals(true, asked)
    }

    @Test
    fun `a disabled row is not a control and says so`() {
        var asked: Boolean? = null
        row(checked = false, enabled = false) { asked = it }

        rule.onNode(isToggleable()).assertIsNotEnabled()

        assertNull(asked)
    }
}
