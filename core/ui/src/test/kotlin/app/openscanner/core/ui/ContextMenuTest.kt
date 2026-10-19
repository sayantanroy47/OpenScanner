// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.center
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/**
 * The right-click menu and the keyboard's way through a list (FR-UX-008). A mouse's secondary press opens the same
 * choices a long press leads to, and the arrow keys move focus from one row to the next.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContextMenuTest {
    @get:Rule
    val rule = createComposeRule()

    // Every row and menu reads its colours and type from the app theme, so each test composes its content inside it.
    private fun themed(content: @Composable () -> Unit) = rule.setContent { OpenScannerTheme { content() } }

    @Test
    fun a_secondary_click_opens_the_menu_and_choosing_an_item_runs_it() {
        var chosen = ""
        themed {
            OsContextMenuArea(
                modifier = Modifier.testTag("row"),
                items = {
                    listOf(
                        OsContextItem("Open") { chosen = "open" },
                        OsContextItem("Select") { chosen = "select" },
                    )
                },
            ) {
                Text("Row")
            }
        }
        rule.onNodeWithText("Select").assertDoesNotExist()

        rule.onNodeWithTag("row").performMouseInput { click(center, MouseButton.Secondary) }

        rule.onNodeWithText("Open").assertIsDisplayed()
        rule.onNodeWithText("Select").assertIsDisplayed()
        rule.onNodeWithText("Select").performClick()

        assertEquals("select", chosen)
        rule.onNodeWithText("Select").assertDoesNotExist()
    }

    @Test
    fun a_primary_click_does_not_open_the_menu() {
        themed {
            OsContextMenuArea(
                modifier = Modifier.testTag("row"),
                items = { listOf(OsContextItem("Open") {}) },
            ) {
                Text("Row")
            }
        }

        rule.onNodeWithTag("row").performMouseInput { click(center, MouseButton.Primary) }

        rule.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun a_touch_long_press_does_not_open_the_context_menu() {
        themed {
            OsContextMenuArea(
                modifier = Modifier.testTag("row"),
                items = { listOf(OsContextItem("Open") {}) },
            ) {
                Text("Row")
            }
        }

        rule.onNodeWithTag("row").performTouchInput { longClick(center) }

        rule.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun the_arrow_keys_move_focus_from_one_row_to_the_next() {
        val first = FocusRequester()
        themed { FocusableRows(first = first) }
        rule.runOnIdle { first.requestFocus() }
        rule.onNodeWithTag("row0").assert(isFocused())

        rule.onNodeWithTag("row0").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("row1").assert(isFocused())

        rule.onNodeWithTag("row1").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("row2").assert(isFocused())

        rule.onNodeWithTag("row2").performKeyInput { pressKey(Key.DirectionUp) }
        rule.onNodeWithTag("row1").assert(isFocused())
    }
}

/** Three focusable rows stacked vertically, the first holding [first] so a test can start focus there. */
@Composable
private fun FocusableRows(first: FocusRequester) {
    Column {
        repeat(3) { index ->
            Box(
                Modifier
                    .testTag("row$index")
                    .size(120.dp)
                    .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                    .focusable(),
            ) {
                Text("Row $index")
            }
        }
    }
}
