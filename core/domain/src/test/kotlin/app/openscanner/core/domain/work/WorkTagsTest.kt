// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The tag convention that puts a WorkManager job in the ledger (Milestone R P2), and how one job's state becomes a row:
 * queued, running, waiting with its reason, failed with its reason, done, or not shown at all.
 */
class WorkTagsTest {
    private val reading = WorkTags.tags(WorkKind.READING_TEXT, documentId = "doc-1")

    private fun snapshot(
        state: WorkSnapshotState,
        tags: Set<String> = reading,
        done: Int? = null,
        total: Int? = null,
        reasonKey: String? = null,
        unmetered: Boolean = false,
        charging: Boolean = false,
        attempts: Int = 0,
    ) = WorkSnapshot(
        id = "1234",
        state = state,
        tags = tags,
        done = done,
        total = total,
        reasonKey = reasonKey,
        needsUnmeteredNetwork = unmetered,
        needsCharging = charging,
        runAttemptCount = attempts,
    )

    @Test
    fun `the tags name the kind and the document, and only a periodic request is marked periodic`() {
        assertThat(reading).containsExactly("os.work.reading_text", "os.doc.doc-1")
        assertThat(WorkTags.tags(WorkKind.BACKUP, periodic = true)).containsExactly("os.work.backup", "os.periodic")
        assertThat(WorkTags.kindOf(reading)).isEqualTo(WorkKind.READING_TEXT)
        assertThat(WorkTags.documentOf(reading)).isEqualTo("doc-1")
    }

    @Test
    fun `every kind has its own stable key`() {
        assertThat(WorkKind.entries.map { it.key }.toSet()).hasSize(WorkKind.entries.size)
        assertThat(WorkTags.allKindTags).contains("os.work.sending")
        assertThat(WorkKind.fromKey("making_smaller")).isEqualTo(WorkKind.MAKING_SMALLER)
        assertThat(WorkKind.fromKey("no_such_kind")).isNull()
    }

    @Test
    fun `progress and failure data use the ledger's keys`() {
        assertThat(WorkTags.progress(3, 12, "Invoice March").toMap())
            .containsExactly("os.done", 3, "os.total", 12, "os.title", "Invoice March")
        assertThat(WorkTags.failure(FailReason.NO_SPACE).toMap()).containsExactly("os.reason", "no_space")
    }

    @Test
    fun `a job without a ledger tag is not shown`() {
        assertThat(snapshot(WorkSnapshotState.RUNNING, tags = setOf("openscanner-trash-purge")).toItem("wm")).isNull()
    }

    @Test
    fun `a running job has its real number, its document and Stop`() {
        val item = snapshot(WorkSnapshotState.RUNNING, done = 3, total = 12).toItem("wm", title = "Invoice March")

        assertThat(item?.key).isEqualTo("wm:1234")
        assertThat(item?.kind).isEqualTo(WorkKind.READING_TEXT)
        assertThat(item?.state).isEqualTo(WorkState.Running)
        assertThat(item?.progress).isEqualTo(WorkCount(done = 3, total = 12))
        assertThat(item?.document).isEqualTo(WorkDocument(id = "doc-1", title = "Invoice March"))
        assertThat(item?.actions).containsExactly(WorkAction.STOP)
    }

    @Test
    fun `a number without a total is no number`() {
        assertThat(snapshot(WorkSnapshotState.RUNNING, done = 3, total = 0).toItem("wm")?.progress).isNull()
        assertThat(snapshot(WorkSnapshotState.RUNNING, done = 3).toItem("wm")?.progress).isNull()
    }

    @Test
    fun `enqueued behind an unmetered network is waiting for Wi-Fi, and offers Send now when the feature can`() {
        val item = snapshot(WorkSnapshotState.ENQUEUED, unmetered = true)
            .toItem("wm", extraActions = setOf(WorkAction.SEND_NOW, WorkAction.TRY_AGAIN))

        assertThat(item?.state).isEqualTo(WorkState.Waiting(WaitReason.WIFI))
        assertThat(item?.actions).containsExactly(WorkAction.STOP, WorkAction.SEND_NOW)
    }

    @Test
    fun `enqueued behind a charger waits to charge, and after a failed attempt waits to try again`() {
        assertThat(snapshot(WorkSnapshotState.ENQUEUED, charging = true).toItem("wm")?.state)
            .isEqualTo(WorkState.Waiting(WaitReason.CHARGING))
        assertThat(snapshot(WorkSnapshotState.ENQUEUED, attempts = 1).toItem("wm")?.state)
            .isEqualTo(WorkState.Waiting(WaitReason.RETRY))
    }

    @Test
    fun `merely enqueued or blocked is queued`() {
        assertThat(snapshot(WorkSnapshotState.ENQUEUED).toItem("wm")?.state).isEqualTo(WorkState.Queued)
        assertThat(snapshot(WorkSnapshotState.BLOCKED, unmetered = true).toItem("wm")?.state).isEqualTo(WorkState.Queued)
    }

    @Test
    fun `a failure carries its reason, and Try again only when the feature offers it`() {
        val bare = snapshot(WorkSnapshotState.FAILED, reasonKey = "no_connection").toItem("wm")
        val retryable = snapshot(WorkSnapshotState.FAILED, reasonKey = "no_connection")
            .toItem("wm", extraActions = setOf(WorkAction.TRY_AGAIN, WorkAction.SEND_NOW))

        assertThat(bare?.state).isEqualTo(WorkState.Failed(FailReason.NO_CONNECTION))
        assertThat(bare?.actions).isEmpty()
        assertThat(retryable?.actions).containsExactly(WorkAction.TRY_AGAIN)
    }

    @Test
    fun `an unknown failure reason reads as unknown`() {
        assertThat(snapshot(WorkSnapshotState.FAILED, reasonKey = "gremlins").toItem("wm")?.state)
            .isEqualTo(WorkState.Failed(FailReason.UNKNOWN))
    }

    @Test
    fun `done is shown with no actions, and a cancelled job is not shown`() {
        val done = snapshot(WorkSnapshotState.SUCCEEDED).toItem("wm")

        assertThat(done?.state).isEqualTo(WorkState.Done())
        assertThat(done?.actions).isEmpty()
        assertThat(snapshot(WorkSnapshotState.CANCELLED).toItem("wm")).isNull()
    }

    @Test
    fun `a periodic job is shown only while it runs or after it failed`() {
        val backup = WorkTags.tags(WorkKind.BACKUP, periodic = true)

        assertThat(snapshot(WorkSnapshotState.ENQUEUED, tags = backup, unmetered = true).toItem("wm")).isNull()
        assertThat(snapshot(WorkSnapshotState.RUNNING, tags = backup).toItem("wm")?.state).isEqualTo(WorkState.Running)
        assertThat(snapshot(WorkSnapshotState.FAILED, tags = backup).toItem("wm")?.state)
            .isEqualTo(WorkState.Failed(FailReason.UNKNOWN))
    }
}
