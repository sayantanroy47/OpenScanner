// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The held delete's snackbar (Milestone R D4): Undo cancels it, the 8-second window closing commits it, and a screen
 * outside the shell, with no snackbar to undo from, commits at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PendingDeleteOfferTest {
    @get:Rule
    val rule = createComposeRule()

    private val events = mutableListOf<String>()
    private var offer: PendingDeleteOffer? = null

    /** The shell's arrangement in miniature: one host state, its undo host in the local, and the snackbar host drawn. */
    private fun inShell(content: @Composable () -> Unit) = rule.setContent {
        OpenScannerTheme {
            val state = remember { SnackbarHostState() }
            val host = rememberUndoHost(state)
            CompositionLocalProvider(LocalUndoHost provides host) {
                Box {
                    content()
                    OsSnackbarHost(state)
                }
            }
        }
    }

    private fun offerDelete() {
        rule.runOnIdle {
            offer?.offer("In Trash", "Undo", { events += "commit" }) { events += "undo" }
        }
    }

    @Test
    fun outside_the_shell_the_delete_is_committed_at_once() {
        rule.setContent { OpenScannerTheme { offer = rememberPendingDelete() } }

        offerDelete()

        rule.runOnIdle { assertEquals(listOf("commit"), events) }
    }

    @Test
    fun undo_cancels_the_delete_and_it_is_never_committed() {
        inShell { offer = rememberPendingDelete() }
        // The countdown ring animates for the whole window, so an auto-advancing clock would run past it while idling.
        rule.mainClock.autoAdvance = false
        offerDelete()
        rule.mainClock.advanceTimeBy(500L)

        rule.onNodeWithText("Undo").performClick()
        rule.mainClock.advanceTimeBy(500L)

        rule.runOnIdle { assertEquals(listOf("undo"), events) }
    }

    @Test
    fun the_window_closing_after_eight_seconds_commits_the_delete() {
        inShell { offer = rememberPendingDelete() }
        rule.mainClock.autoAdvance = false
        offerDelete()

        rule.mainClock.advanceTimeBy(7_000L)
        rule.runOnIdle { assertTrue(events.isEmpty(), "still inside the window") }
        rule.onNodeWithText("In Trash").assertExists()

        rule.mainClock.advanceTimeBy(2_000L)
        rule.runOnIdle { assertEquals(listOf("commit"), events) }
    }
}
