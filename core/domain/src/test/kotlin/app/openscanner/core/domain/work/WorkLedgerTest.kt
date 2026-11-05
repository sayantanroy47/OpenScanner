// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A source whose jobs the test sets, and which records the actions it was asked to carry out. */
private class FakeReporter(override val source: String) : WorkReporter {
    val jobs = MutableStateFlow<List<WorkItem>>(emptyList())
    val performed = mutableListOf<Pair<String, WorkAction>>()

    override val items: Flow<List<WorkItem>> get() = jobs

    override suspend fun perform(item: WorkItem, action: WorkAction): Boolean {
        performed += item.key to action
        return true
    }
}

/** A source that fails as soon as it is read. */
private class BrokenReporter : WorkReporter {
    override val source: String = "broken"
    override val items: Flow<List<WorkItem>> = flow { error("the database is locked") }

    override suspend fun perform(item: WorkItem, action: WorkAction): Boolean = false
}

/**
 * The one model of background work (Milestone R P2): every source merged, in the sheet's order, with the chip's numbers,
 * and each action sent to the source that owns the job.
 */
class WorkLedgerTest {
    private val manager = FakeReporter("wm")
    private val sending = FakeReporter("send")

    private fun item(
        source: String,
        id: String,
        state: WorkState,
        kind: WorkKind = WorkKind.READING_TEXT,
        updatedAt: Long? = null,
        actions: Set<WorkAction> = setOf(WorkAction.STOP),
    ) = WorkItem(key = WorkLedger.keyOf(source, id), kind = kind, state = state, actions = actions, updatedAt = updatedAt)

    @Test
    fun `a ledger with no sources is empty, and the chip hides`() = runTest {
        val ledger = WorkLedger(emptySet())

        assertThat(ledger.items.first()).isEmpty()
        assertThat(ledger.counts.first().showsChip).isFalse()
    }

    @Test
    fun `jobs from every source are merged, failures first, then running, waiting, queued, done`() = runTest {
        manager.jobs.value = listOf(
            item("wm", "done", WorkState.Done()),
            item("wm", "reading", WorkState.Running),
            item("wm", "queued", WorkState.Queued),
        )
        sending.jobs.value = listOf(
            item("send", "wifi", WorkState.Waiting(WaitReason.WIFI), kind = WorkKind.SENDING),
            item("send", "email", WorkState.Failed(FailReason.NO_CONNECTION), kind = WorkKind.SENDING),
        )
        val ledger = WorkLedger(setOf(manager, sending))

        assertThat(ledger.items.first().map { it.key })
            .containsExactly("send:email", "wm:reading", "send:wifi", "wm:queued", "wm:done").inOrder()
    }

    @Test
    fun `within a group the most recently updated comes first`() {
        val ordered = WorkLedger.order(
            listOf(
                item("wm", "older", WorkState.Running, updatedAt = 1L),
                item("wm", "newer", WorkState.Running, updatedAt = 2L),
            ),
        )

        assertThat(ordered.map { it.key }).containsExactly("wm:newer", "wm:older").inOrder()
    }

    @Test
    fun `the chip counts what runs and what failed, not what waits or is queued`() = runTest {
        manager.jobs.value = listOf(
            item("wm", "a", WorkState.Running),
            item("wm", "b", WorkState.Queued),
            item("wm", "c", WorkState.Done()),
        )
        sending.jobs.value = listOf(
            item("send", "d", WorkState.Waiting(WaitReason.WIFI)),
            item("send", "e", WorkState.Failed(FailReason.SIGN_IN)),
        )
        val counts = WorkLedger(setOf(manager, sending)).counts.first()

        assertThat(counts).isEqualTo(WorkCounts(running = 1, waiting = 1, queued = 1, failed = 1, done = 1))
        assertThat(counts.active).isEqualTo(1)
        assertThat(counts.showsChip).isTrue()
    }

    @Test
    fun `only failed work still shows the chip, and only done work hides it`() {
        assertThat(WorkCounts(failed = 1).showsChip).isTrue()
        assertThat(WorkCounts(done = 4).showsChip).isFalse()
    }

    @Test
    fun `a job that only waits or is queued does not show the chip as working`() {
        assertThat(WorkCounts(waiting = 1).showsChip).isFalse()
        assertThat(WorkCounts(queued = 2).showsChip).isFalse()
        assertThat(WorkCounts(waiting = 1, queued = 2).active).isEqualTo(0)
    }

    @Test
    fun `an action goes to the source that reported the job`() = runTest {
        val job = item("send", "12", WorkState.Waiting(WaitReason.WIFI), actions = setOf(WorkAction.STOP, WorkAction.SEND_NOW))
        val ledger = WorkLedger(setOf(manager, sending))

        assertThat(ledger.perform(job, WorkAction.SEND_NOW)).isTrue()

        assertThat(sending.performed).containsExactly("send:12" to WorkAction.SEND_NOW)
        assertThat(manager.performed).isEmpty()
    }

    @Test
    fun `an action the job does not offer, or from a source that is gone, does nothing`() = runTest {
        val ledger = WorkLedger(setOf(manager))
        val running = item("wm", "1", WorkState.Running, actions = setOf(WorkAction.STOP))
        val orphan = item("gone", "1", WorkState.Running)

        assertThat(ledger.perform(running, WorkAction.TRY_AGAIN)).isFalse()
        assertThat(ledger.perform(orphan, WorkAction.STOP)).isFalse()
        assertThat(manager.performed).isEmpty()
    }

    @Test
    fun `a source that fails is read as empty rather than hiding everything else`() = runTest {
        manager.jobs.value = listOf(item("wm", "a", WorkState.Running))
        val ledger = WorkLedger(setOf(manager, BrokenReporter()))

        assertThat(ledger.items.first { it.isNotEmpty() }.map { it.key }).containsExactly("wm:a")
    }
}
