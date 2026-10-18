// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.adaptive.OsWindowSize
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertTrue

/**
 * The workspace as a person meets it, through [ViewerWorkspaceScreen] and the real viewer ([PdfViewerContent]) for each pane (FR-VWR-011).
 * On an expanded window both documents are on screen; on a compact one only the document in front is drawn. Written, not run.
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
    private val library = FixtureLibrary(mapOf(first to "First document", second to "Second document"))
    private val states = mapOf(first to fixtureViewer("First document"), second to fixtureViewer("Second document"))

    /** Shows the workspace with [open] documents in its tabs; the tab strip is drawn only when more than one is open. */
    private fun show(widthDp: Float, front: DocumentId, partner: DocumentId?, open: List<DocumentId> = listOf(first, second)) {
        val tabs = ViewerTabs()
        open.forEach { tabs.open(it) }
        tabs.select(front)
        tabs.setPartner(partner)
        // The theme is part of the tree the workspace reads its colours and type from, so it wraps the content as the app does.
        compose.setContent {
            OpenScannerTheme {
                CompositionLocalProvider(LocalOsWindowSize provides OsWindowSize(widthDp = widthDp, heightDp = WINDOW_HEIGHT_DP)) {
                    Box(Modifier.fillMaxSize()) {
                        ViewerWorkspaceScreen(
                            documentId = front,
                            tabs = tabs,
                            library = library,
                            onBack = {},
                            pane = { id, paneModifier, _ ->
                                PdfViewerContent(
                                    state = checkNotNull(states[id]),
                                    images = emptyMap(),
                                    onAction = {},
                                    onBack = {},
                                    onOpenExternal = {},
                                    modifier = paneModifier.testTag("pane-${id.value}"),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun on_an_expanded_window_the_partner_is_drawn_beside_the_document_in_front() {
        show(widthDp = EXPANDED_WIDTH_DP, front = second, partner = first)

        compose.onNodeWithTag("pane-second").assertIsDisplayed()
        compose.onNodeWithTag("pane-first").assertIsDisplayed()
        compose.onAllNodesWithTag("pane-first").assertCountEquals(1)
    }

    @Test
    fun on_a_compact_window_only_the_document_in_front_is_drawn() {
        show(widthDp = COMPACT_WIDTH_DP, front = second, partner = first)

        compose.onNodeWithTag("pane-second").assertIsDisplayed()
        compose.onAllNodesWithTag("pane-first").assertCountEquals(0)
    }

    @Test
    fun a_single_document_is_one_pane_even_on_an_expanded_window() {
        show(widthDp = EXPANDED_WIDTH_DP, front = first, partner = null)

        compose.onAllNodesWithTag("pane-first").assertCountEquals(1)
        compose.onAllNodesWithTag("pane-second").assertCountEquals(0)
    }

    @Test
    fun the_tab_strip_names_each_open_document_when_there_is_more_than_one() {
        show(widthDp = EXPANDED_WIDTH_DP, front = first, partner = null)

        // The pane's own chrome also names its document, so the check is that each title is drawn somewhere, not once.
        assertTrue(compose.onAllNodesWithText("First document").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("Second document").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun the_tab_strip_is_not_drawn_for_a_single_document() {
        show(widthDp = EXPANDED_WIDTH_DP, front = first, partner = null, open = listOf(first))

        compose.onAllNodesWithText("Second document").assertCountEquals(0)
    }

    private companion object {
        const val EXPANDED_WIDTH_DP = 1280f
        const val COMPACT_WIDTH_DP = 360f
        const val WINDOW_HEIGHT_DP = 800f
    }
}
