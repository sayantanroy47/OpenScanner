// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The worker's request handling (phase 4.5). Opening a real descriptor needs a ParcelFileDescriptor, which only the device has, so the
 * open path is covered by the app's instrumented test. These tests cover what the host does with requests it can answer without one.
 */
class PdfWorkerHostTest {
    private object UnusedEngine : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = error("The host test never opens a document")
    }

    @Test
    fun `every query on a handle the worker does not hold is refused as an unknown document`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)
        val replies = mutableListOf<PdfWorkerReply>()
        val requests = listOf(
            PdfWorkerRequest.PageSize(1, 9L, 0),
            PdfWorkerRequest.PageLabel(2, 9L, 0),
            PdfWorkerRequest.Outline(3, 9L),
            PdfWorkerRequest.Links(4, 9L, 0),
            PdfWorkerRequest.PageText(5, 9L, 0),
            PdfWorkerRequest.Render(6, 9L, TileRequest(0, 1f, 0, 0, 4, 4)),
        )

        for (request in requests) host.submit(request.requestId, request) { replies += it }
        advanceUntilIdle()

        assertThat(replies).hasSize(requests.size)
        assertThat(replies.distinct()).containsExactly(PdfWorkerReply.Failed(PdfWorkerFailure.UNKNOWN_DOCUMENT, "No such document"))
    }

    @Test
    fun `closing a handle the worker does not hold still answers Closed`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)
        val replies = mutableListOf<PdfWorkerReply>()

        host.submit(1, PdfWorkerRequest.Close(1, 42L)) { replies += it }
        advanceUntilIdle()

        assertThat(replies).containsExactly(PdfWorkerReply.Closed)
    }

    @Test
    fun `a descriptor that cannot be read is a parser failure for that request only`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)
        val replies = mutableListOf<PdfWorkerReply>()
        val broken = PdfWorkerRequest.Open(1, descriptor = { throw IllegalStateException("gone") })

        host.submit(broken.requestId, broken) { replies += it }
        host.submit(2, PdfWorkerRequest.Close(2, 1L)) { replies += it }
        advanceUntilIdle()

        assertThat(replies).containsExactly(
            PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR, "IllegalStateException"),
            PdfWorkerReply.Closed,
        )
    }

    @Test
    fun `a request cancelled before it runs gets no reply`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)
        val replies = mutableListOf<PdfWorkerReply>()
        val request = PdfWorkerRequest.PageSize(7, 9L, 0)

        host.submit(request.requestId, request) { replies += it }
        host.cancel(request.requestId)
        advanceUntilIdle()

        assertThat(replies).isEmpty()
    }

    @Test
    fun `each request gets exactly one reply`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)
        val replies = mutableListOf<Int>()

        for (id in 1..5) {
            host.submit(id, PdfWorkerRequest.Outline(id, 9L)) { replies += id }
        }
        advanceUntilIdle()

        assertThat(replies.sorted()).containsExactly(1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun `closing the host with nothing open does nothing and does not throw`() = runTest {
        val host = PdfWorkerHost(UnusedEngine, this)

        host.close()
        advanceUntilIdle()
    }
}
