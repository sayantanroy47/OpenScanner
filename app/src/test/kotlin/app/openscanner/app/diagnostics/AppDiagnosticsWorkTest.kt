// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.diagnostics

import androidx.work.WorkInfo
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The background-work line of the diagnostics report: one line per kind, counted by state (A13c-001). */
class AppDiagnosticsWorkTest {
    @Test
    fun `no queued work reads as nothing queued`() {
        assertThat(workLines(emptyList())).containsExactly("nothing queued")
    }

    @Test
    fun `each job is counted under its own kind, not under other`() {
        val jobs = listOf(
            QueuedJob(WorkInfo.State.RUNNING, WorkTags.tags(WorkKind.READING_TEXT)),
            QueuedJob(WorkInfo.State.ENQUEUED, WorkTags.tags(WorkKind.READING_TEXT)),
            QueuedJob(WorkInfo.State.SUCCEEDED, WorkTags.tags(WorkKind.MAKING_SMALLER)),
        )

        assertThat(workLines(jobs)).containsExactly(
            "making_smaller: 0 running, 0 waiting, 1 done, 0 failed, 0 cancelled",
            "reading_text: 1 running, 1 waiting, 0 done, 0 failed, 0 cancelled",
        ).inOrder()
    }

    @Test
    fun `a document tag on a job does not replace its kind`() {
        val jobs = listOf(QueuedJob(WorkInfo.State.FAILED, WorkTags.tags(WorkKind.PREPARING_PAGES, "doc-1")))

        assertThat(workLines(jobs)).containsExactly("preparing_pages: 0 running, 0 waiting, 0 done, 1 failed, 0 cancelled")
    }

    @Test
    fun `a job with no kind tag is counted as other`() {
        val jobs = listOf(QueuedJob(WorkInfo.State.CANCELLED, setOf("unrelated")))

        assertThat(workLines(jobs)).containsExactly("other: 0 running, 0 waiting, 0 done, 0 failed, 1 cancelled")
    }
}
