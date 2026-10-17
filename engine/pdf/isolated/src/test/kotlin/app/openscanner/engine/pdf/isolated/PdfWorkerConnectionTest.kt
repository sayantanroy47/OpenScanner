// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertFailsWith

/**
 * The client side of the worker connection (phase 4.5): one worker at a time, a watchdog on every call, and a restart after death.
 * The transport is a fake; the Android link is exercised on the device.
 */
class PdfWorkerConnectionTest {
    /** A worker that opens every file with handle 1 and answers queries with fixed values. */
    private fun answering(): suspend (PdfWorkerRequest) -> PdfWorkerReply = { request ->
        when (request) {
            is PdfWorkerRequest.Open -> PdfWorkerReply.Opened(handle = 1L, pageCount = 2)
            is PdfWorkerRequest.PageSize -> PdfWorkerReply.Size(612f, 792f)
            is PdfWorkerRequest.Close -> PdfWorkerReply.Closed
            else -> PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR)
        }
    }

    @Test
    fun `the first open starts a worker and the next open reuses it`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)

        val first = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }
        val second = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        assertThat(factory.links).hasSize(1)
        assertThat(first.epoch).isEqualTo(second.epoch)
        assertThat(first.reply).isEqualTo(PdfWorkerReply.Opened(1L, 2))
    }

    @Test
    fun `a call on a document goes to the worker that opened it`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        val reply = connection.call(opened.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 0) }

        assertThat(reply).isEqualTo(PdfWorkerReply.Size(612f, 792f))
        assertThat(factory.links.single().sent.last()).isInstanceOf(PdfWorkerRequest.PageSize::class.java)
    }

    @Test
    fun `a call on a document whose worker is gone is refused without being sent`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        factory.links.single().simulateDeath()

        assertFailsWith<PdfWorkerLostException> {
            connection.call(opened.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        }
        assertThat(factory.links.single().sent).hasSize(1)
    }

    @Test
    fun `the next open after a death starts a new worker, with a new epoch`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        val before = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        factory.links.single().simulateDeath()
        val after = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        assertThat(factory.links).hasSize(2)
        assertThat(after.epoch).isNotEqualTo(before.epoch)
        assertThat(connection.isLinked).isTrue()
    }

    @Test
    fun `a death during a call is thrown to the caller and the link is forgotten`() = runTest {
        val factory = FakeLinkFactory { request ->
            if (request is PdfWorkerRequest.PageSize) throw PdfWorkerDiedException() else answering()(request)
        }
        val connection = PdfWorkerConnection(factory)
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        assertFailsWith<PdfWorkerDiedException> {
            connection.call(opened.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        }
        assertThat(connection.isLinked).isFalse()
    }

    @Test
    fun `a worker that never answers is stopped and forgotten after the watchdog`() = runTest {
        val factory = FakeLinkFactory { request ->
            if (request is PdfWorkerRequest.PageSize) wedged(request) else answering()(request)
        }
        val connection = PdfWorkerConnection(factory, PdfWorkerTimeouts(query = 500L))
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        assertFailsWith<PdfWorkerTimeoutException> {
            connection.call(opened.epoch, 500L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        }

        assertThat(factory.links.single().killed).isTrue()
        assertThat(connection.isLinked).isFalse()
        assertFailsWith<PdfWorkerLostException> {
            connection.call(opened.epoch, 500L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        }
    }

    @Test
    fun `a caller that is cancelled tells the worker to stop that request`() = runTest {
        val factory = FakeLinkFactory { request ->
            if (request is PdfWorkerRequest.Render) wedged(request) else answering()(request)
        }
        val connection = PdfWorkerConnection(factory)
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }
        val call = launch {
            connection.call(opened.epoch, 60_000L) { PdfWorkerRequest.Render(it, 1L, render()) }
        }
        runCurrent()

        call.cancel()
        call.join()

        val renderId = factory.links.single().sent.last().requestId
        assertThat(factory.links.single().cancelled).containsExactly(renderId)
        assertThat(factory.links.single().killed).isFalse()
        assertThat(connection.isLinked).isTrue()
    }

    @Test
    fun `a death report from an old worker does not drop the current one`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }
        val old = factory.links.single()
        old.simulateDeath()
        val current = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        old.simulateDeath()

        assertThat(connection.isLinked).isTrue()
        val reply = connection.call(current.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        assertThat(reply).isInstanceOf(PdfWorkerReply.Size::class.java)
    }

    @Test
    fun `close releases the link and the next open starts another worker`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        connection.close()
        connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }

        assertThat(factory.links[0].closed).isTrue()
        assertThat(factory.links).hasSize(2)
    }

    @Test
    fun `every request gets its own increasing id`() = runTest {
        val factory = FakeLinkFactory(answering())
        val connection = PdfWorkerConnection(factory)
        val opened = connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }
        connection.call(opened.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 0) }
        connection.call(opened.epoch, 1_000L) { PdfWorkerRequest.PageSize(it, 1L, 1) }

        val ids = factory.links.single().sent.map { it.requestId }
        assertThat(ids.zipWithNext().all { (earlier, later) -> earlier < later }).isTrue()
        assertThat(ids.toSet()).hasSize(3)
    }

    @Test
    fun `a wedged open is reported as a timeout and the next open starts a worker`() = runTest {
        val factory = FakeLinkFactory { request -> if (request is PdfWorkerRequest.Open) wedged(request) else answering()(request) }
        val connection = PdfWorkerConnection(factory, PdfWorkerTimeouts(open = 1_000L))

        assertFailsWith<PdfWorkerTimeoutException> {
            connection.open { PdfWorkerRequest.Open(it, unusedDescriptor) }
        }
        assertThat(connection.isLinked).isFalse()
        advanceUntilIdle()
    }

    private fun render() = TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 8, height = 8)
}
