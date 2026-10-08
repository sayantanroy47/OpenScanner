// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.privacy

import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The ledger is the database's, newest first, counted by outcome, and capped (M1 1.9-02). */
class RoomEgressAuditLogTest {
    private val log = RoomEgressAuditLog(FakeDocumentStore().egressEntries, TestDispatchers(eager = true))

    private fun entry(outcome: EgressOutcome, at: Long, host: String = "h", received: Long = 0) = EgressEntry(
        purpose = EgressPurpose.LANGUAGE_PACK_DOWNLOAD,
        destination = host,
        outcome = outcome,
        bytesSent = 10,
        bytesReceived = received,
        at = at,
    )

    @Test
    fun an_entry_comes_back_exactly_as_written() = runTest {
        log.record(entry(EgressOutcome.ALLOWED, at = 5, host = "huggingface.co", received = 1234))

        val back = log.entries().single()

        assertThat(back.destination).isEqualTo("huggingface.co")
        assertThat(back.bytesReceived).isEqualTo(1234L)
        assertThat(back.bytesSent).isEqualTo(10L)
        assertThat(back.purpose).isEqualTo(EgressPurpose.LANGUAGE_PACK_DOWNLOAD)
        assertThat(back.outcome).isEqualTo(EgressOutcome.ALLOWED)
    }

    @Test
    fun the_ledger_lists_newest_first_and_counts_by_outcome() = runTest {
        log.record(entry(EgressOutcome.BLOCKED, at = 1, host = "blocked:abc"))
        log.record(entry(EgressOutcome.ALLOWED, at = 3, host = "two"))
        log.record(entry(EgressOutcome.ALLOWED, at = 2, host = "one"))

        assertThat(log.entries().map { it.destination }).containsExactly("two", "one", "blocked:abc").inOrder()
        assertThat(log.blockedCount()).isEqualTo(1)
        assertThat(log.allowedCount()).isEqualTo(2)
    }

    @Test
    fun clearing_the_ledger_empties_it() = runTest {
        log.record(entry(EgressOutcome.ALLOWED, at = 1))

        log.clear()

        assertThat(log.entries()).isEmpty()
        assertThat(log.allowedCount()).isEqualTo(0)
    }

    @Test
    fun the_ledger_keeps_only_the_newest_entries() = runTest {
        repeat(RoomEgressAuditLog.MAX_ENTRIES + 20) { log.record(entry(EgressOutcome.FAILED, at = it.toLong())) }

        val all = log.entries(limit = Int.MAX_VALUE)

        assertThat(all).hasSize(RoomEgressAuditLog.MAX_ENTRIES)
        assertThat(all.first().at).isEqualTo((RoomEgressAuditLog.MAX_ENTRIES + 19).toLong())
    }
}
