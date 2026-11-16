// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.ParcelFileDescriptor
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The worker's side (phase 4.5): runs each request against a [PdfEngine] and hands the reply back. It runs inside the isolated process,
 * where the app's own engine is the MuPDF engine and nothing else.
 *
 * Each request runs in its own coroutine, so a slow render does not hold up a query on another document, and a [cancel] can stop a
 * render that the app no longer wants. The documents themselves serialise their native work (see the MuPDF document actor), so the host
 * does not add a lock of its own.
 *
 * A document is opened from the descriptor the app sent, as a [PdfSource.Descriptor], with the password the open request carried. The engine
 * reads the same bytes the app holds and nothing is copied to disk. The descriptor stays open until its document is closed.
 */
class PdfWorkerHost(
    private val engine: PdfEngine,
    private val scope: CoroutineScope,
    private val maxDocuments: Int = MAX_DOCUMENTS,
) {
    private class Held(val document: PdfDocument, val release: () -> Unit)

    private val documents = ConcurrentHashMap<Long, Held>()
    private val jobs = ConcurrentHashMap<Int, Job>()
    private val nextHandle = AtomicLong(1L)

    /** Runs [request] and calls [respond] with its reply. Exactly one reply per request, unless it was cancelled first. */
    fun submit(requestId: Int, request: PdfWorkerRequest, respond: (PdfWorkerReply) -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val reply = try {
                handle(request)
            } catch (cancelled: CancellationException) {
                PdfWorkerReply.Failed(PdfWorkerFailure.CANCELLED, "The request was cancelled")
            } catch (refused: IllegalArgumentException) {
                PdfWorkerReply.Failed(PdfWorkerFailure.BAD_REQUEST, refused.message ?: "The request was not valid")
            } catch (failure: Throwable) {
                // Anything the parser throws ends this one request, and the worker stays up for the next.
                PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR, failure::class.java.simpleName)
            } finally {
                jobs.remove(requestId)
            }
            respond(reply)
        }
        jobs[requestId] = job
        job.start()
    }

    /** Stops the request [requestId] if it is still running. Its reply is then CANCELLED, which nobody is waiting for. */
    fun cancel(requestId: Int) {
        jobs.remove(requestId)?.cancel()
    }

    /** Closes every open document and releases its descriptor. Called when the worker is told to stop. */
    fun close() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        scope.launch(NonCancellable) {
            documents.keys.toList().forEach { handle -> release(handle) }
        }
    }

    private suspend fun handle(request: PdfWorkerRequest): PdfWorkerReply = when (request) {
        is PdfWorkerRequest.Open -> {
            open(request)
        }

        is PdfWorkerRequest.PageSize -> {
            withDocument(request.handle) { document ->
                val size = document.pageSize(request.page)
                PdfWorkerReply.Size(size.width, size.height)
            }
        }

        is PdfWorkerRequest.PageSizes -> {
            withDocument(request.handle) { document ->
                require(request.from >= 0 && request.count in 1..MAX_SIZE_WINDOW) { "A size window is 1 to $MAX_SIZE_WINDOW pages" }
                val sizes = ArrayList<PdfSize>(request.count)
                for (offset in 0 until request.count) sizes += document.pageSize(request.from + offset)
                PdfWorkerReply.Sizes(sizes)
            }
        }

        is PdfWorkerRequest.PageLabel -> {
            withDocument(request.handle) { document ->
                PdfWorkerReply.Label(document.pageLabel(request.page))
            }
        }

        is PdfWorkerRequest.Outline -> {
            withDocument(request.handle) { document ->
                PdfWorkerReply.OutlineItems(document.outline())
            }
        }

        is PdfWorkerRequest.Links -> {
            withDocument(request.handle) { document ->
                PdfWorkerReply.LinkList(document.links(request.page))
            }
        }

        is PdfWorkerRequest.PageText -> {
            withDocument(request.handle) { document ->
                PdfWorkerReply.Text(document.pageText(request.page))
            }
        }

        is PdfWorkerRequest.Render -> {
            withDocument(request.handle) { document ->
                PdfWorkerReply.Tile(document.renderTile(request.tile))
            }
        }

        is PdfWorkerRequest.Close -> {
            release(request.handle)
            PdfWorkerReply.Closed
        }
    }

    /** Opens the file the descriptor reads. The descriptor is closed here if the open fails, and kept with the document otherwise. */
    private suspend fun open(request: PdfWorkerRequest.Open): PdfWorkerReply {
        if (documents.size >= maxDocuments) {
            // The descriptor came with the request and is refused with it, so it is closed here rather than left to the collector.
            runCatching { request.descriptor().close() }
            return PdfWorkerReply.Failed(PdfWorkerFailure.TOO_MANY_DOCUMENTS, "The worker already holds $maxDocuments documents")
        }
        val descriptor: ParcelFileDescriptor = request.descriptor()
        var kept = false
        try {
            // The engine duplicates the descriptor for as long as the document is open, so this copy is released with the document.
            val document = engine.open(PdfSource.Descriptor(descriptor.fd), request.password)
            val handle = nextHandle.getAndIncrement()
            documents[handle] = Held(document) { descriptor.close() }
            kept = true
            return PdfWorkerReply.Opened(handle, document.pageCount)
        } catch (refused: PdfOpenException) {
            return PdfWorkerReply.Failed(refused.reason.toWorkerFailure(), refused.message ?: refused.reason.name)
        } finally {
            if (!kept) descriptor.close()
        }
    }

    private suspend fun withDocument(handle: Long, block: suspend (PdfDocument) -> PdfWorkerReply): PdfWorkerReply {
        val held = documents[handle] ?: return PdfWorkerReply.Failed(PdfWorkerFailure.UNKNOWN_DOCUMENT, "No such document")
        return block(held.document)
    }

    /** Closes the document under [handle] and releases its descriptor. A handle that is already gone does nothing. */
    private suspend fun release(handle: Long) {
        val held = documents.remove(handle) ?: return
        withContext(NonCancellable) {
            try {
                held.document.close()
            } finally {
                held.release()
            }
        }
    }

    private fun PdfOpenFailure.toWorkerFailure(): PdfWorkerFailure = when (this) {
        PdfOpenFailure.PASSWORD_REQUIRED -> PdfWorkerFailure.PASSWORD_REQUIRED
        PdfOpenFailure.WRONG_PASSWORD -> PdfWorkerFailure.WRONG_PASSWORD
        PdfOpenFailure.UNREADABLE -> PdfWorkerFailure.UNREADABLE
        PdfOpenFailure.NO_PAGES -> PdfWorkerFailure.NO_PAGES
        PdfOpenFailure.UNSAFE -> PdfWorkerFailure.PARSER_ERROR
    }

    companion object {
        /** How many documents one worker holds at once. The app opens one at a time, so this only bounds a misbehaving caller. */
        const val MAX_DOCUMENTS: Int = 4

        /** The most page sizes one [PdfWorkerRequest.PageSizes] may ask for. A window of this size is a few kilobytes. */
        const val MAX_SIZE_WINDOW: Int = 256
    }
}
