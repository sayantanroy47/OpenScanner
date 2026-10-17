// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The workspace's panes and tabs as a user meets them (FR-VWR-011): on a wide window both documents are on screen, and on a
 * compact one only the document in front is drawn. Each pane is tagged with its document, so the test finds it by its tag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ViewerWorkspaceUiTest {
    private val screenshot = OsScreenshotRule()

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val compose: ComposeContentTestRule get() = screenshot.compose

    private val first = DocumentId("first")
    private val second = DocumentId("second")

    private fun show(state: ViewerTabsState, wide: Boolean) {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                WorkspaceLayout(
                    state = state,
                    wide = wide,
                    titleOf = { id -> if (id == first) "First document" else "Second document" },
                    onSelect = {},
                    onClose = {},
                    onPartner = {},
                    pane = { id, modifier, _ ->
                        Box(modifier = modifier.testTag("pane-${id.value}"))
                    },
                    onBack = {},
                )
            }
        }
    }

    @Test
    fun on_a_wide_window_the_partner_is_drawn_beside_the_document_in_front() {
        show(ViewerTabsState(tabs = listOf(first, second), active = second, partner = first), wide = true)

        compose.onNodeWithTag("pane-second").assertIsDisplayed()
        compose.onNodeWithTag("pane-first").assertIsDisplayed()
        compose.onAllNodesWithTag("pane-first").assertCountEquals(1)
    }

    @Test
    fun on_a_compact_window_only_the_document_in_front_is_drawn() {
        show(ViewerTabsState(tabs = listOf(first, second), active = second, partner = first), wide = false)

        compose.onNodeWithTag("pane-second").assertIsDisplayed()
        compose.onAllNodesWithTag("pane-first").assertCountEquals(0)
    }

    @Test
    fun a_single_document_is_one_pane_even_on_a_wide_window() {
        show(ViewerTabsState(tabs = listOf(first), active = first, partner = null), wide = true)

        compose.onAllNodesWithTag("pane-first").assertCountEquals(1)
        compose.onAllNodesWithTag("pane-second").assertCountEquals(0)
    }

    @Test
    fun the_tab_strip_names_each_open_document_once_there_is_more_than_one() {
        show(ViewerTabsState(tabs = listOf(first, second), active = first, partner = null), wide = true)

        compose.onNodeWithText("First document").assertIsDisplayed()
        compose.onNodeWithText("Second document").assertIsDisplayed()
    }

    @Test
    fun the_tab_strip_is_not_drawn_for_a_single_document() {
        show(ViewerTabsState(tabs = listOf(first), active = first, partner = null), wide = true)

        compose.onAllNodesWithTag("pane-first").assertCountEquals(1)
        compose.onAllNodesWithText("Second document").assertCountEquals(0)
    }
}
