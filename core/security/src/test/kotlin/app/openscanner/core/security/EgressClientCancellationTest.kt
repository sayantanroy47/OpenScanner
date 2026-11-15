// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A request cancelled part way still writes its ledger row: the bytes it moved left the device (NFR-PRIV-001). The ledger here refuses
 * every write from a cancelled coroutine, as a suspending database call does, so the row exists only if the write runs uncancellable.
 */
class EgressClientCancellationTest {
    private val inner = InMemoryEgressAuditLog()
    private val ledger = object : EgressAuditLog {
        override suspend fun record(entry: EgressEntry) {
            currentCoroutineContext().ensureActive()
            inner.record(entry)
        }

        override suspend fun entries(limit: Int): List<EgressEntry> = inner.entries(limit)

        override suspend fun blockedCount(): Int = inner.blockedCount()

        override suspend fun allowedCount(): Int = inner.allowedCount()

        override suspend fun clear() = inner.clear()
    }

    @Test
    fun `the bytes a cancelled request moved are still written to the ledger`() = runBlocking {
        val client = EgressClient(ledger, UnconfinedDispatchers()) { EgressConsent.DownloadsOnly }
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://example.test/pack.onnx") { meter ->
                meter.addReceived(500)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()

        job.cancelAndJoin()

        val rows = inner.entries(limit = 10)
        assertEquals(1, rows.size)
        assertEquals(EgressOutcome.FAILED, rows[0].outcome)
        assertEquals("error_egress_cancelled", rows[0].errorKey)
        assertEquals(500L, rows[0].bytesReceived)
    }

    @Test
    fun `a transfer that blocks in the socket stops at its next block once its coroutine is cancelled`() = runBlocking {
        // R12a-011: a blocking read never suspends, so only the meter's block check can stop it. The loop is bounded so a regression
        // ends the test with a wrong count rather than a hang.
        val client = EgressClient(ledger, UnconfinedDispatchers()) { EgressConsent.DownloadsOnly }
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://example.test/pack.onnx") { meter ->
                started.complete(Unit)
                repeat(MAX_BLOCKS) {
                    meter.ensureAllowed()
                    meter.addReceived(1)
                    Thread.sleep(1)
                }
            }
        }
        started.await()
        delay(20)

        job.cancelAndJoin()

        val rows = inner.entries(limit = 10)
        assertEquals(1, rows.size)
        assertEquals(EgressOutcome.FAILED, rows[0].outcome)
        assertTrue(rows[0].bytesReceived < MAX_BLOCKS)
    }

    private companion object {
        const val MAX_BLOCKS = 200
    }
}
