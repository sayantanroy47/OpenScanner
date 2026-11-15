// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.undo

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * An in-memory stand-in for the settings file. It is what survives a "process death" in these tests: a second
 * [PendingDeletes] built over the same store is the app starting again with the file the first one wrote.
 */
private class MemoryPendingDeleteStore : PendingDeleteStore {
    private val value = MutableStateFlow<List<PendingDelete>>(emptyList())
    override val entries: Flow<List<PendingDelete>> get() = value

    /** When true, every write fails the way a full disk does (R14b). */
    var failWrites = false

    override suspend fun read(): List<PendingDelete> = value.value

    override suspend fun update(transform: (List<PendingDelete>) -> List<PendingDelete>) {
        if (failWrites) throw java.io.IOException("no space left on device")
        value.value = transform(value.value)
    }
}

/** A committer that records what it deleted, and can be told to fail. */
private class RecordingCommitter(override val kind: String, var failing: Boolean = false) : PendingDeleteCommitter {
    val committed = mutableListOf<String>()

    override suspend fun commit(id: String) {
        if (failing) error("the disk is busy")
        committed += id
    }
}

/**
 * The held delete (Milestone R D4): a process death during an undo window completes the delete on the next start, Undo
 * cancels it, and a second commit does nothing.
 */
class PendingDeletesTest {
    private val store = MemoryPendingDeleteStore()
    private val rules = RecordingCommitter(kind = "rule")
    private var clock = 1_000L

    private fun TestScope.newProcess(committers: Set<PendingDeleteCommitter> = setOf(rules)) =
        PendingDeletes(store, committers, backgroundScope, now = { clock })

    @Test
    fun `scheduling persists the id and kind before anything else happens`() = runTest {
        val deletes = newProcess()

        deletes.schedule("r1", "rule")

        assertThat(store.read()).containsExactly(PendingDelete(id = "r1", kind = "rule", scheduledAt = 1_000L))
        assertThat(rules.committed).isEmpty()
    }

    @Test
    fun `a process death during the window completes the delete on the next start`() = runTest {
        newProcess().schedule("r1", "rule")
        // The process dies here: no commit, no cancel. The next start builds a new instance over the same file.
        val nextStart = newProcess()

        val report = nextStart.settle()

        assertThat(rules.committed).containsExactly("r1")
        assertThat(store.read()).isEmpty()
        assertThat(report).isEqualTo(SettleReport(committed = 1))
    }

    @Test
    fun `undo cancels the delete and a later commit does nothing`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")

        assertThat(deletes.cancel("r1", "rule")).isTrue()
        assertThat(deletes.commit("r1", "rule")).isFalse()

        assertThat(rules.committed).isEmpty()
        assertThat(store.read()).isEmpty()
    }

    @Test
    fun `a second commit is idempotent`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")

        assertThat(deletes.commit("r1", "rule")).isTrue()
        assertThat(deletes.commit("r1", "rule")).isFalse()

        assertThat(rules.committed).containsExactly("r1")
    }

    @Test
    fun `undo after the window closed has nothing to put back`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")
        deletes.commit("r1", "rule")

        assertThat(deletes.cancel("r1", "rule")).isFalse()
    }

    @Test
    fun `settle leaves this process's open windows alone`() = runTest {
        newProcess().schedule("old", "rule")
        val deletes = newProcess()
        deletes.schedule("open", "rule")

        deletes.settle()

        assertThat(rules.committed).containsExactly("old")
        assertThat(store.read().map { it.id }).containsExactly("open")
    }

    @Test
    fun `settle goes oldest first`() = runTest {
        val before = newProcess()
        clock = 3_000L
        before.schedule("third", "rule")
        clock = 1_000L
        before.schedule("first", "rule")
        clock = 2_000L
        before.schedule("second", "rule")

        newProcess().settle()

        assertThat(rules.committed).containsExactly("first", "second", "third").inOrder()
    }

    @Test
    fun `a kind no committer handles is dropped, so the thing shows again rather than being lost`() = runTest {
        newProcess().schedule("k1", "automation_key")

        val report = newProcess().settle()

        assertThat(report).isEqualTo(SettleReport(dropped = 1))
        assertThat(store.read()).isEmpty()
        assertThat(rules.committed).isEmpty()
    }

    @Test
    fun `a failing committer is retried on the next start and given up on after three`() = runTest {
        rules.failing = true
        newProcess().schedule("r1", "rule")

        assertThat(newProcess().settle()).isEqualTo(SettleReport(retried = 1))
        assertThat(store.read().single().attempts).isEqualTo(1)
        assertThat(newProcess().settle()).isEqualTo(SettleReport(retried = 1))
        assertThat(newProcess().settle()).isEqualTo(SettleReport(dropped = 1))

        assertThat(store.read()).isEmpty()
    }

    @Test
    fun `a failed commit keeps the entry for the next start, which then completes it`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")
        rules.failing = true

        assertThat(deletes.commit("r1", "rule")).isFalse()
        rules.failing = false
        newProcess().settle()

        assertThat(rules.committed).containsExactly("r1")
        assertThat(store.read()).isEmpty()
    }

    @Test
    fun `a store write that fails in commit later is logged, not thrown into the app scope`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")
        store.failWrites = true

        // The job runs in backgroundScope: an exception would fail this test. The committer ran, so the thing is deleted.
        deletes.commitLater("r1", "rule")
        runCurrent()

        assertThat(rules.committed).containsExactly("r1")
        // The entry could not be cleared; the next start commits it again, which the committer allows.
        store.failWrites = false
        newProcess().settle()
        assertThat(store.read()).isEmpty()
    }

    @Test
    fun `scheduling the same key twice keeps one entry`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")
        clock = 5_000L
        deletes.schedule("r1", "rule")

        assertThat(store.read()).containsExactly(PendingDelete(id = "r1", kind = "rule", scheduledAt = 5_000L))
    }

    @Test
    fun `the same id under two kinds is two held deletes`() = runTest {
        val pins = RecordingCommitter(kind = "home_pin")
        val deletes = newProcess(setOf(rules, pins))
        deletes.schedule("1", "rule")
        deletes.schedule("1", "home_pin")

        deletes.commit("1", "home_pin")

        assertThat(pins.committed).containsExactly("1")
        assertThat(rules.committed).isEmpty()
        assertThat(store.read().map { it.kind }).containsExactly("rule")
    }

    @Test
    fun `pending ids are listed per kind, so a list can keep them hidden`() = runTest {
        val deletes = newProcess(setOf(rules, RecordingCommitter(kind = "home_pin")))
        deletes.schedule("r1", "rule")
        deletes.schedule("p1", "home_pin")

        assertThat(deletes.pendingIds("rule").first()).containsExactly("r1")
    }

    @Test
    fun `commit later runs in the long-lived scope`() = runTest {
        val deletes = newProcess()
        deletes.schedule("r1", "rule")

        deletes.commitLater("r1", "rule")
        runCurrent()

        assertThat(rules.committed).containsExactly("r1")
    }

    @Test
    fun `the file survives a write and a read, and an empty file reads as no held deletes`() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val file = PendingDeleteFile(listOf(PendingDelete(id = "r1", kind = "rule", scheduledAt = 42L, attempts = 1)))

        val back = json.decodeFromString(PendingDeleteFile.serializer(), json.encodeToString(PendingDeleteFile.serializer(), file))

        assertThat(back).isEqualTo(file)
        assertThat(json.decodeFromString(PendingDeleteFile.serializer(), "{}")).isEqualTo(PendingDeleteFile.Default)
    }
}
