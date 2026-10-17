// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.ParcelFileDescriptor
import kotlinx.coroutines.awaitCancellation

/**
 * A test-only stand-in for the Android link. It records what the app sent and answers with a script. Nothing here runs in the app.
 */
internal class FakeLink(
    private val script: suspend (PdfWorkerRequest) -> PdfWorkerReply,
) : PdfWorkerLink {
    val sent = mutableListOf<PdfWorkerRequest>()
    val cancelled = mutableListOf<Int>()
    var killed = false
        private set
    var closed = false
        private set
    lateinit var died: () -> Unit

    override suspend fun send(request: PdfWorkerRequest): PdfWorkerReply {
        sent += request
        return script(request)
    }

    override fun cancel(requestId: Int) {
        cancelled += requestId
    }

    override fun kill() {
        killed = true
    }

    override fun close() {
        closed = true
    }

    /** Simulates the worker process dying: the link reports it, as the Android link does. */
    fun simulateDeath() {
        died()
    }
}

/** A factory that makes one [FakeLink] per connect, each answering with [script]. */
internal class FakeLinkFactory(
    private val script: suspend (PdfWorkerRequest) -> PdfWorkerReply,
) : PdfWorkerLinkFactory {
    val links = mutableListOf<FakeLink>()

    override fun connect(onDied: () -> Unit): PdfWorkerLink {
        val link = FakeLink(script)
        link.died = onDied
        links += link
        return link
    }
}

/** The descriptor a request carries in tests. Nothing in tests reads it, because no test opens a real file. */
internal val unusedDescriptor: () -> ParcelFileDescriptor = { error("The fake transport never asks for a descriptor") }

/** A script that never answers: the worker is wedged. */
internal suspend fun wedged(@Suppress("UNUSED_PARAMETER") request: PdfWorkerRequest): PdfWorkerReply = awaitCancellation()
