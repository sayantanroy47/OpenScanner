// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ctrl+Z runs the newest undo still on offer, once, and never an undo that has already run (FR-UX-005, FR-UX-008). */
class UndoHostTest {
    @Test
    fun with_no_undo_on_offer_ctrl_z_is_not_used() = runTest {
        val host = UndoHost(SnackbarHostState(), backgroundScope)

        assertFalse(host.undoLast())
    }

    @Test
    fun ctrl_z_runs_the_undo_on_offer_once() = runTest {
        val host = UndoHost(SnackbarHostState(), backgroundScope)
        val undone = mutableListOf<String>()
        host.showUndo("Page deleted", "Undo") { undone += "page" }
        runCurrent()

        assertTrue(host.undoLast())
        runCurrent()

        assertEquals(listOf("page"), undone)
        assertFalse(host.undoLast())
    }

    @Test
    fun ctrl_z_undoes_the_newest_step_and_leaves_the_older_one_alone() = runTest {
        val host = UndoHost(SnackbarHostState(), backgroundScope)
        val undone = mutableListOf<String>()
        host.showUndo("Deleted one", "Undo") { undone += "one" }
        runCurrent()
        host.showUndo("Deleted two", "Undo") { undone += "two" }
        runCurrent()

        assertTrue(host.undoLast())
        runCurrent()

        assertEquals(listOf("two"), undone)
    }

    @Test
    fun a_queued_undo_that_ctrl_z_already_ran_is_not_run_again_by_its_button() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        val undone = mutableListOf<String>()
        host.showUndo("Deleted A", "Undo") { undone += "a" }
        runCurrent()
        // B queues behind A's snackbar. Ctrl+Z takes B (the newest) and dismisses A's snackbar, so B then shows.
        host.showUndo("Deleted B", "Undo") { undone += "b" }
        runCurrent()
        assertTrue(host.undoLast())
        runCurrent()

        // Tapping B's button now must not undo B a second time.
        hostState.currentSnackbarData?.performAction()
        runCurrent()

        assertEquals(listOf("b"), undone)
    }

    @Test
    fun an_undo_whose_button_was_tapped_runs_once_and_is_no_longer_offered() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        val undone = mutableListOf<String>()
        host.showUndo("Deleted", "Undo") { undone += "deleted" }
        runCurrent()

        hostState.currentSnackbarData?.performAction()
        runCurrent()

        assertEquals(listOf("deleted"), undone)
        assertFalse(host.undoLast())
    }
}
