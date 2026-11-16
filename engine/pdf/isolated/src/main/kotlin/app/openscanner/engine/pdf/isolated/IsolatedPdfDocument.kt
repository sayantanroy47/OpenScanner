// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * A document that lives in the worker process (phase 4.5). The app holds only its handle and the epoch of the worker that opened it;
 * every method is one request to the worker, with the worker's watchdog.
 *
 * When the worker is lost (it died, it stopped answering, or it has been restarted since this document was opened), the document
 * reports that rather than failing in an unexplained way: queries throw [PdfOpenException] with [PdfOpenFailure.UNSAFE], and a render
 * returns null, as it does for a page that cannot be drawn. The caller closes the document and, if it wants the file, opens it again.
 */
internal class IsolatedPdfDocument(
    private val connection: PdfWorkerConnection,
    private val epoch: Long,
    private val handle: Long,
    override val pageCount: Int,
) : PdfDocument {
    @Volatile
    private var closed = false

    /** Page sizes do not change, so they are asked for once. */
    private val sizes = ConcurrentHashMap<Int, PdfSize>()

    /**
     * The size of [index]. A miss asks the worker for a window of pages from [index] on, not for one page, so a viewer that reads
     * every page in turn makes one call a window rather than one a page (A7-021).
     */
    override suspend fun pageSize(index: Int): PdfSize {
        checkPage(index)
        sizes[index]?.let { return it }
        val count = minOf(SIZE_WINDOW, pageCount - index)
        val window = when (val reply = query { PdfWorkerRequest.PageSizes(it, handle, index, count) }) {
            is PdfWorkerReply.Sizes -> reply.sizes
            else -> throw unexpected(reply)
        }
        if (window.size != count) throw unsafe()
        window.forEachIndexed { offset, size -> sizes[index + offset] = size }
        return window.first()
    }

    override suspend fun pageLabel(index: Int): String {
        checkPage(index)
        return when (val reply = query { PdfWorkerRequest.PageLabel(it, handle, index) }) {
            is PdfWorkerReply.Label -> reply.text.ifBlank { (index + 1).toString() }
            else -> throw unexpected(reply)
        }
    }

    override suspend fun outline(): List<PdfOutlineItem> =
        when (val reply = query { PdfWorkerRequest.Outline(it, handle) }) {
            is PdfWorkerReply.OutlineItems -> reply.items
            else -> throw unexpected(reply)
        }

    override suspend fun links(index: Int): List<PdfLink> {
        checkPage(index)
        return when (val reply = query { PdfWorkerRequest.Links(it, handle, index) }) {
            is PdfWorkerReply.LinkList -> reply.links
            else -> throw unexpected(reply)
        }
    }

    override suspend fun pageText(index: Int): PdfPageText {
        checkPage(index)
        return when (val reply = query { PdfWorkerRequest.PageText(it, handle, index) }) {
            is PdfWorkerReply.Text -> reply.text
            else -> throw unexpected(reply)
        }
    }

    /**
     * A tile from the worker. Any loss, timeout or parser failure is null, so the viewer draws the page from a coarser tile instead of
     * failing: the next query on this document then reports the loss.
     */
    override suspend fun renderTile(request: TileRequest): RenderedTile? {
        checkPage(request.page)
        require(request.scale > 0f && request.width > 0 && request.height > 0) { "A tile has a scale and a size" }
        ensureOpen()
        val reply = try {
            connection.call(epoch, connection.watchdogs.render) { PdfWorkerRequest.Render(it, handle, request) }
        } catch (lost: PdfWorkerLostException) {
            return null
        } catch (died: PdfWorkerDiedException) {
            return null
        } catch (timeout: PdfWorkerTimeoutException) {
            return null
        }
        return when (reply) {
            is PdfWorkerReply.Tile -> reply.tile

            is PdfWorkerReply.Failed -> if (reply.failure == PdfWorkerFailure.CANCELLED) {
                throw CancellationException("The render was cancelled")
            } else {
                null
            }

            else -> null
        }
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        // The close must reach the worker even when the caller has been cancelled. The worker holds only a few documents, so one
        // left open by a cancelled import would take a slot for good and make every later file fail to open.
        withContext(NonCancellable) {
            try {
                connection.call(epoch, connection.watchdogs.query) { PdfWorkerRequest.Close(it, handle) }
            } catch (lost: PdfWorkerLostException) {
                // The worker that held the document is gone, and took the document with it.
            } catch (died: PdfWorkerDiedException) {
                // Likewise: a worker that died has released everything it held.
            } catch (timeout: PdfWorkerTimeoutException) {
                // The watchdog has already stopped the worker, which releases the document.
            }
        }
    }

    /** One query on the worker, with every loss mapped to the same "could not be opened safely" answer. */
    private suspend fun query(build: (Int) -> PdfWorkerRequest): PdfWorkerReply {
        ensureOpen()
        val reply = try {
            connection.call(epoch, connection.watchdogs.query, build)
        } catch (lost: PdfWorkerLostException) {
            throw unsafe()
        } catch (died: PdfWorkerDiedException) {
            throw unsafe()
        } catch (timeout: PdfWorkerTimeoutException) {
            throw unsafe()
        }
        return when (reply) {
            is PdfWorkerReply.Failed -> when (reply.failure) {
                PdfWorkerFailure.CANCELLED -> throw CancellationException("The query was cancelled")
                PdfWorkerFailure.BAD_REQUEST -> throw IllegalArgumentException(reply.message)
                else -> throw unsafe()
            }

            else -> reply
        }
    }

    /** Refuses work once [close] has been asked for, as the in-process engine does. */
    private fun ensureOpen() {
        if (closed) throw CancellationException("The PDF was closed")
    }

    private fun checkPage(index: Int) {
        require(index in 0 until pageCount) { "Page $index is not in a document of $pageCount pages" }
    }

    private fun unexpected(reply: PdfWorkerReply): PdfOpenException =
        PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker answered with ${reply::class.simpleName}")

    private fun unsafe(): PdfOpenException =
        PdfOpenException(PdfOpenFailure.UNSAFE, "This file could not be opened safely")

    private companion object {
        /** How many page sizes one miss asks for: a window from the page asked for on, at most the worker's limit. */
        const val SIZE_WINDOW: Int = 64
    }
}
