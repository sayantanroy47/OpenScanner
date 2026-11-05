// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/**
 * A request that reached its destination stays Sent when its ledger row cannot be written. Reporting it as failed would make the caller
 * retry a request that already went out, so a document could be uploaded twice.
 */
class EgressLedgerWriteTest {
    private val inner = InMemoryEgressAuditLog()
    private val ledgerRefusesSentRows = object : EgressAuditLog {
        override suspend fun record(entry: EgressEntry) {
            if (entry.outcome == EgressOutcome.ALLOWED) throw IOException("disk full")
            inner.record(entry)
        }

        override suspend fun entries(limit: Int): List<EgressEntry> = inner.entries(limit)

        override suspend fun blockedCount(): Int = inner.blockedCount()

        override suspend fun allowedCount(): Int = inner.allowedCount()

        override suspend fun clear() = inner.clear()
    }

    @Test
    fun `a request that was sent is reported as sent when its ledger row cannot be written`() = runBlocking {
        val client = EgressClient(ledgerRefusesSentRows, UnconfinedDispatchers()) { EgressConsent.DownloadsOnly }

        val result = client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://example.test/pack.onnx") { meter ->
            meter.addSent(10)
            "uploaded"
        }

        assertEquals(EgressResult.Sent("uploaded"), result)
    }
}
