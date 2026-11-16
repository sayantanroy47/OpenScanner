// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.ui.unit.dp
import app.openscanner.core.domain.work.WorkCount
import app.openscanner.core.domain.work.WorkCounts
import app.openscanner.core.domain.work.WorkItem
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The dock's label rule (N2: labels drop below 360 dp or at 1.5x text) and the work chip's ring (P2). */
class DockAndWorkChipRulesTest {
    @Test
    fun labels_show_at_360_dp_and_wider_at_normal_text() {
        assertThat(dockLabelsShown(widthDp = 360f, fontScale = 1f)).isTrue()
        assertThat(dockLabelsShown(widthDp = 411f, fontScale = 1.2f)).isTrue()
    }

    @Test
    fun labels_drop_below_360_dp() {
        assertThat(dockLabelsShown(widthDp = 359.9f, fontScale = 1f)).isFalse()
        assertThat(dockLabelsShown(widthDp = 320f, fontScale = 1f)).isFalse()
    }

    @Test
    fun labels_drop_at_one_and_a_half_times_text_and_beyond() {
        assertThat(dockLabelsShown(widthDp = 411f, fontScale = 1.49f)).isTrue()
        assertThat(dockLabelsShown(widthDp = 411f, fontScale = 1.5f)).isFalse()
        assertThat(dockLabelsShown(widthDp = 411f, fontScale = 2f)).isFalse()
    }

    @Test
    fun the_bar_is_56_dp_at_rest_and_52_dp_slimmed() {
        assertThat(DOCK_BAR_HEIGHT.value).isEqualTo(56f)
        assertThat(DOCK_BAR_SLIM_HEIGHT.value).isEqualTo(52f)
    }

    @Test
    fun the_dock_clearance_is_the_same_slimmed_or_at_rest_so_a_list_does_not_re_pad() {
        // At rest the dock measures 56 dp of bar plus 48 dp of padding; slimmed it measures 4 dp less. The clearance is equal either way.
        val rest = restingDockClearance(measuredDock = 104.dp, slim = false)
        val slimmed = restingDockClearance(measuredDock = 100.dp, slim = true)

        assertThat(slimmed.value).isEqualTo(rest.value)
    }

    @Test
    fun the_work_chip_height_is_in_the_clearance_while_the_dock_is_slimmed() {
        // The measured height includes the chip (ShellDock's Column), so a chip that appears while the bar is slim adds its height.
        val withoutChip = restingDockClearance(measuredDock = 100.dp, slim = true)
        val withChip = restingDockClearance(measuredDock = 100.dp + 42.dp, slim = true)

        assertThat(withChip.value - withoutChip.value).isEqualTo(42f)
    }

    @Test
    fun the_ring_is_empty_while_no_job_can_count() {
        val items = listOf(item("a", WorkState.Queued), item("b", WorkState.Running))

        assertThat(workChipRing(items)).isEqualTo(0f)
    }

    @Test
    fun the_ring_is_the_mean_of_the_jobs_that_can_count() {
        val items = listOf(
            item("a", WorkState.Running, WorkCount(done = 1, total = 4)),
            item("b", WorkState.Running, WorkCount(done = 3, total = 4)),
            item("c", WorkState.Queued),
        )

        assertThat(workChipRing(items)).isWithin(0.0001f).of(0.5f)
    }

    @Test
    fun a_job_that_only_waits_does_not_move_the_ring() {
        val items = listOf(
            item("a", WorkState.Waiting(app.openscanner.core.domain.work.WaitReason.CHARGING), WorkCount(done = 3, total = 4)),
            item("b", WorkState.Running, WorkCount(done = 1, total = 4)),
        )

        assertThat(workChipRing(items)).isWithin(0.0001f).of(0.25f)
    }

    @Test
    fun the_chip_shows_while_work_runs_or_has_failed_and_not_otherwise() {
        assertThat(WorkCounts(running = 1).showsChip).isTrue()
        assertThat(WorkCounts(failed = 1).showsChip).isTrue()
        assertThat(WorkCounts(done = 4).showsChip).isFalse()
    }

    @Test
    fun the_failed_chip_shows_only_on_a_screen_without_the_dock_and_not_on_camera_or_review() {
        assertThat(failedChipShows(dockShown = false, cameraOrReview = false, unacknowledged = 1)).isTrue()
        assertThat(failedChipShows(dockShown = true, cameraOrReview = false, unacknowledged = 1)).isFalse()
        assertThat(failedChipShows(dockShown = false, cameraOrReview = true, unacknowledged = 1)).isFalse()
        assertThat(failedChipShows(dockShown = false, cameraOrReview = false, unacknowledged = 0)).isFalse()
    }

    @Test
    fun a_dismissed_failure_leaves_the_chip_and_the_sheet_but_a_running_job_stays() {
        val items = listOf(
            failed("a"),
            failed("b"),
            item("c", WorkState.Running),
        )

        assertThat(unacknowledgedFailureKeys(items, dismissed = emptySet())).containsExactly("wm:a", "wm:b")
        assertThat(unacknowledgedFailureKeys(items, dismissed = setOf("wm:a"))).containsExactly("wm:b")
        assertThat(unacknowledgedFailureKeys(items, dismissed = setOf("wm:a", "wm:b"))).isEmpty()
        // The chip counts and the sheet lists what is not dismissed: the dismissed failure is gone from both (DT2-029).
        assertThat(itemsNotDismissed(items, setOf("wm:a")).map { it.key }).containsExactly("wm:b", "wm:c").inOrder()
        assertThat(WorkCounts.of(itemsNotDismissed(items, setOf("wm:a", "wm:b"))).showsChip).isTrue()
        assertThat(WorkCounts.of(itemsNotDismissed(items, setOf("wm:a", "wm:b"))).failed).isEqualTo(0)
    }

    @Test
    fun the_failed_row_expires_for_the_failures_it_showed_and_returns_for_new_ones() {
        val shown = setOf("wm:a")

        assertThat(failedRowExpiredFor(unacknowledged = shown, expiredFor = shown)).isTrue()
        // A new failure is a new message: the row comes back for it.
        assertThat(failedRowExpiredFor(unacknowledged = setOf("wm:a", "wm:b"), expiredFor = shown)).isFalse()
        assertThat(failedRowExpiredFor(unacknowledged = emptySet(), expiredFor = emptySet())).isFalse()
    }

    private fun failed(key: String) = item(key, WorkState.Failed(app.openscanner.core.domain.work.FailReason.UNKNOWN))

    private fun item(key: String, state: WorkState, progress: WorkCount? = null) = WorkItem(
        key = "wm:$key",
        kind = WorkKind.READING_TEXT,
        state = state,
        progress = progress,
    )
}
