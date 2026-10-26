// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ctrl+Z runs the newest undo still on offer, once, and never an undo that has already run (FR-UX-005, FR-UX-008). An offer
 * lasts 8 seconds with the ring (Milestone R D4) and ends in exactly one of Undo or "closed", which a held delete commits on.
 */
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

    @Test
    fun an_undo_offer_lasts_eight_seconds_with_the_ring() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        host.showUndo("In Trash", "Undo") { }
        runCurrent()

        val visuals = hostState.currentSnackbarData?.visuals as? OsSnackbarVisuals
        assertNotNull(visuals)
        assertEquals(8_000L, visuals?.countdownMillis)
        // Indefinite, because the host's countdown is the one timer: Material's "short" would close it at 4 seconds.
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
    }

    @Test
    fun the_window_stretches_for_the_accessibility_timeout_and_never_shrinks() = runTest {
        val longer = UndoHost(SnackbarHostState(), backgroundScope) { it * 2 }
        val shorter = UndoHost(SnackbarHostState(), backgroundScope) { it / 2 }

        assertEquals(16_000L, longer.windowMillis())
        assertEquals(8_000L, shorter.windowMillis())
    }

    @Test
    fun a_forever_timeout_still_ends_the_window_so_a_held_delete_happens() = runTest {
        val forever = UndoHost(SnackbarHostState(), backgroundScope) { Long.MAX_VALUE }

        assertEquals(UndoHost.MAX_WINDOW_MILLIS, forever.windowMillis())
    }

    @Test
    fun a_plain_snackbar_keeps_materials_timing_and_has_no_ring() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        host.show("Copied")
        runCurrent()

        val visuals = hostState.currentSnackbarData?.visuals as? OsSnackbarVisuals
        assertNotNull(visuals)
        assertNull(visuals?.countdownMillis)
        assertEquals(SnackbarDuration.Short, visuals?.duration)
    }

    @Test
    fun an_offer_that_closes_without_undo_runs_on_closed_once_and_never_the_undo() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        val events = mutableListOf<String>()
        host.offerUndo("In Trash", "Undo", onClosed = { events += "closed" }) { events += "undone" }
        runCurrent()

        hostState.currentSnackbarData?.dismiss()
        runCurrent()

        assertEquals(listOf("closed"), events)
        assertFalse(host.undoLast())
    }

    @Test
    fun an_offer_undone_by_its_button_never_runs_on_closed() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        val events = mutableListOf<String>()
        host.offerUndo("In Trash", "Undo", onClosed = { events += "closed" }) { events += "undone" }
        runCurrent()

        hostState.currentSnackbarData?.performAction()
        runCurrent()

        assertEquals(listOf("undone"), events)
    }

    @Test
    fun an_offer_undone_by_ctrl_z_never_runs_on_closed() = runTest {
        val hostState = SnackbarHostState()
        val host = UndoHost(hostState, backgroundScope)
        val events = mutableListOf<String>()
        host.offerUndo("In Trash", "Undo", onClosed = { events += "closed" }) { events += "undone" }
        runCurrent()

        assertTrue(host.undoLast())
        runCurrent()

        assertEquals(listOf("undone"), events)
    }

    @Test
    fun an_offer_whose_screen_goes_away_counts_as_closed() = runTest {
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job())
        val host = UndoHost(SnackbarHostState(), screen)
        val events = mutableListOf<String>()
        host.offerUndo("In Trash", "Undo", onClosed = { events += "closed" }) { events += "undone" }
        runCurrent()

        screen.cancel()
        runCurrent()

        assertEquals(listOf("closed"), events)
        assertFalse(host.undoLast())
    }
}
