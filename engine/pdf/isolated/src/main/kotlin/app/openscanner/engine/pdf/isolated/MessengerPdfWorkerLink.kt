// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Android link to the worker (phase 4.5): binds the worker service and talks to it through a Messenger.
 *
 * The bind is `BIND_AUTO_CREATE`, so the system starts the worker process on first use. Its death is seen two ways, and either one is
 * enough: the service connection reports the disconnect, and a binder death recipient reports it if the connection is late. On death,
 * every call in flight fails with [PdfWorkerDiedException] and [onDied] tells the connection to forget the link, so the next file starts
 * a new worker.
 */
class MessengerPdfWorkerLink private constructor(
    private val context: Context,
    private val component: ComponentName,
    private val onDied: () -> Unit,
) : PdfWorkerLink {
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<PdfWorkerReply>>()
    private val dead = AtomicBoolean(false)
    private val connected = CompletableDeferred<Messenger>()
    private val replyTo: Messenger = Messenger(Handler(PdfWireReplies.looper) { message ->
        deliver(message.what, message.arg1, message)
        true
    })

    private val deathRecipient = IBinder.DeathRecipient { markDead() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || dead.get()) return
            try {
                service.linkToDeath(deathRecipient, 0)
            } catch (gone: RemoteException) {
                markDead()
                return
            }
            connected.complete(Messenger(service))
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            markDead()
        }
    }

    init {
        val bound = try {
            context.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)
        } catch (refused: SecurityException) {
            false
        }
        if (!bound) markDead()
    }

    override suspend fun send(request: PdfWorkerRequest): PdfWorkerReply {
        val remote = connected.await()
        if (dead.get()) throw PdfWorkerDiedException()
        val descriptor = when (request) {
            is PdfWorkerRequest.Open -> try {
                request.descriptor()
            } catch (unreadable: Exception) {
                // The file could not be read by the app, so the worker never sees it.
                return PdfWorkerReply.Failed(PdfWorkerFailure.UNREADABLE, "The file cannot be read")
            }
            else -> null
        }
        val waiting = CompletableDeferred<PdfWorkerReply>()
        pending[request.requestId] = waiting
        try {
            remote.send(PdfWire.requestMessage(request, replyTo, descriptor))
            return waiting.await()
        } catch (gone: RemoteException) {
            markDead()
            throw PdfWorkerDiedException()
        } finally {
            pending.remove(request.requestId)
            // The descriptor was duplicated into the transaction when the message was sent; the app's copy is no longer needed.
            descriptor?.close()
        }
    }

    override fun cancel(requestId: Int) {
        if (dead.get() || !connected.isCompleted) return
        val remote = connected.getCompleted()
        try {
            remote.send(PdfWire.cancelMessage(requestId))
        } catch (gone: RemoteException) {
            markDead()
        }
    }

    override fun kill() {
        if (connected.isCompleted && !dead.get()) {
            try {
                connected.getCompleted().send(PdfWire.shutdownMessage())
            } catch (gone: RemoteException) {
                // Already gone, which is what a kill is for.
            }
        }
        close()
    }

    override fun close() {
        // Releasing the binding first means no death callback can arrive for a link we are closing on purpose.
        try {
            context.unbindService(connection)
        } catch (notBound: IllegalArgumentException) {
            // The connection was never bound, or the binding is already gone.
        }
        markDead()
    }

    private fun deliver(what: Int, requestId: Int, message: Message) {
        if (what != PdfWire.MSG_REPLY) return
        val waiting = pending.remove(requestId) ?: return
        val reply = try {
            PdfWire.decodeReply(message)
        } catch (unreadable: RuntimeException) {
            PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR, "The worker sent a reply the app could not read")
        }
        waiting.complete(reply)
    }

    private fun markDead() {
        if (!dead.compareAndSet(false, true)) return
        connected.completeExceptionally(PdfWorkerDiedException())
        pending.values.forEach { it.completeExceptionally(PdfWorkerDiedException()) }
        pending.clear()
        onDied()
    }

    companion object {
        /** A link to the worker that [component] names, bound through [context]. */
        internal fun open(context: Context, component: ComponentName, onDied: () -> Unit): MessengerPdfWorkerLink =
            MessengerPdfWorkerLink(context.applicationContext, component, onDied)
    }
}

/** Makes [MessengerPdfWorkerLink]s to the worker service [component]. */
class MessengerPdfWorkerLinkFactory(
    private val context: Context,
    private val component: ComponentName,
) : PdfWorkerLinkFactory {
    override fun connect(onDied: () -> Unit): PdfWorkerLink = MessengerPdfWorkerLink.open(context, component, onDied)
}
