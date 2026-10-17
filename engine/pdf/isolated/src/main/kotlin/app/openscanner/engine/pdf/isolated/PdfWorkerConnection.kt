// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * The way the app talks to one worker process. The Android implementation is a bound service with a Messenger; a test supplies a
 * fake. Nothing above this interface knows that a process exists.
 */
interface PdfWorkerLink {
    /**
     * Sends [request] and suspends until its reply arrives. Throws [PdfWorkerDiedException] when the worker is gone, before or during the
     * call. A caller that is cancelled stops waiting at once; the connection then asks the worker to stop with [cancel].
     */
    suspend fun send(request: PdfWorkerRequest): PdfWorkerReply

    /** Asks the worker to stop the call [requestId]. Best effort: a call that already answered is unaffected. */
    fun cancel(requestId: Int)

    /** Asks the worker to exit at once (the watchdog's last resort), then releases the link. */
    fun kill()

    /** Releases the link. The worker exits when nothing else holds it. */
    fun close()
}

/** Makes a link to a worker. [onDied] is called, at most once, when the worker's process goes away while the link is in use. */
fun interface PdfWorkerLinkFactory {
    fun connect(onDied: () -> Unit): PdfWorkerLink
}

/**
 * The app's single connection to the worker (phase 4.5): one link at a time, a watchdog on every call, and a clean restart after the
 * worker dies.
 *
 * Every link has an epoch. A document remembers the epoch of the link it was opened on, and a call made on a document whose link is
 * gone is refused with [PdfWorkerLostException] instead of being sent to a new worker that has never heard of the document's handle.
 * A new link is made only by [open], so a dead worker is restarted by the next file the person opens, not in a loop.
 */
class PdfWorkerConnection(
    private val factory: PdfWorkerLinkFactory,
    private val timeouts: PdfWorkerTimeouts = PdfWorkerTimeouts(),
) {
    private val lock = Any()
    private val requestIds = AtomicInteger(0)

    private var link: PdfWorkerLink? = null
    private var epoch: Long = 0L

    /**
     * Opens a document on the worker, starting the worker when none is running. Returns the epoch the document belongs to and the
     * worker's reply. Throws [PdfWorkerDiedException] or [PdfWorkerTimeoutException] when the worker could not open the file safely.
     */
    suspend fun open(build: (requestId: Int) -> PdfWorkerRequest): OpenedOn {
        val (current, currentEpoch) = synchronized(lock) {
            link?.let { it to epoch } ?: run {
                val next = epoch + 1
                epoch = next
                val created = factory.connect(onDied = { died(next) })
                link = created
                created to next
            }
        }
        return OpenedOn(currentEpoch, exchange(current, timeouts.open, build))
    }

    /**
     * Calls the worker for a document opened in [expectedEpoch]. Throws [PdfWorkerLostException] when that worker is gone,
     * [PdfWorkerTimeoutException] when it did not answer within [timeoutMs], and [PdfWorkerDiedException] when it died during the call.
     */
    suspend fun call(expectedEpoch: Long, timeoutMs: Long, build: (requestId: Int) -> PdfWorkerRequest): PdfWorkerReply {
        val current = synchronized(lock) { if (epoch == expectedEpoch) link else null }
            ?: throw PdfWorkerLostException()
        return exchange(current, timeoutMs, build)
    }

    /** The watchdog limits the documents of this connection call with. */
    val watchdogs: PdfWorkerTimeouts get() = timeouts

    /** Whether a worker is currently linked (for diagnostics and tests). */
    val isLinked: Boolean get() = synchronized(lock) { link != null }

    /** Releases the current link, if any. The next open starts a fresh worker. */
    fun close() {
        val closing = synchronized(lock) { link.also { link = null } }
        closing?.close()
    }

    private suspend fun exchange(current: PdfWorkerLink, timeoutMs: Long, build: (Int) -> PdfWorkerRequest): PdfWorkerReply {
        val requestId = requestIds.incrementAndGet()
        val request = build(requestId)
        try {
            return withTimeoutOrNull(timeoutMs) { current.send(request) } ?: run {
                // The worker is wedged. Stop it rather than leave it running a call nobody is waiting for.
                forget(current)
                current.kill()
                throw PdfWorkerTimeoutException()
            }
        } catch (died: PdfWorkerDiedException) {
            forget(current)
            throw died
        } catch (cancelled: CancellationException) {
            current.cancel(requestId)
            throw cancelled
        }
    }

    private fun died(deadEpoch: Long) {
        synchronized(lock) {
            if (epoch == deadEpoch) link = null
        }
    }

    private fun forget(stale: PdfWorkerLink) {
        synchronized(lock) {
            if (link === stale) link = null
        }
    }

    /** The reply plus the epoch of the worker that gave it, so the document can remember which worker holds its handle. */
    class OpenedOn(val epoch: Long, val reply: PdfWorkerReply)
}
