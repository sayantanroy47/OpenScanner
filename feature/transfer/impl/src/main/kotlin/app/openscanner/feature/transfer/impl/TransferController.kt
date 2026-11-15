// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.common.OsLog
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.lan.LanAddress
import app.openscanner.core.security.lan.LanEndpoint
import app.openscanner.core.security.lan.LanOffer
import app.openscanner.core.security.lan.LanServerEvents
import app.openscanner.core.security.lan.LanStopReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Makes the files a transfer offers: each chosen document as a PDF in [folder]. A document that cannot be exported is left out. */
internal fun interface TransferFiles {
    suspend fun prepare(documents: List<DocumentId>, folder: File): List<LanOffer>
}

/** A started server, as the controller sees it. */
internal interface RunningTransfer {
    val endpoint: LanEndpoint

    fun stop()
}

/** Starts a server for [offers] on [address]. Throws when it cannot bind. */
internal fun interface TransferServers {
    fun start(address: LanAddress, offers: List<LanOffer>, events: LanServerEvents): RunningTransfer
}

/** Why a transfer ended, as the screen says it. */
enum class TransferEnd {
    STOPPED,
    IDLE,
    TIME_LIMIT,
    TOO_MANY_PINS,
    WIFI_LOST,
    NO_WIFI,
    EXPORT_FAILED,
    START_FAILED,
}

/** Where a transfer is. */
sealed interface TransferPhase {
    /** Choosing documents. */
    data object Idle : TransferPhase

    /** Exporting the chosen documents and starting the server. */
    data object Preparing : TransferPhase

    /**
     * Serving: the address, the PIN, the certificate's fingerprint (A10-101), what is offered and how many downloads have
     * finished.
     */
    data class Serving(
        val url: String,
        val pin: String,
        /** `3F:9A:...`, the SHA-256 fingerprint of the session's certificate, as the browser's certificate viewer shows it. */
        val fingerprint: String,
        val offered: List<String>,
        val downloads: Int,
        /** How many of the chosen documents could not be made ready, so are not offered: the rest still are, and the screen says so. */
        val skipped: Int = 0,
    ) : TransferPhase

    /** It ended, and why. The person can start again. */
    data class Ended(val reason: TransferEnd) : TransferPhase
}

/**
 * One "Send to a computer" session, from Start to the server stopping (FR-SND-016).
 *
 * It owns the two things that must not outlive the screen: the server and the exported files. Whatever ends the session - Stop,
 * the screen leaving, the server's own expiry or lockout, the Wi-Fi going away or changing address - goes through [finish],
 * which stops the server and deletes the session's folder, so no path leaves either behind. It has no Android in it, so all of
 * that is tested on the host.
 *
 * @param workRoot the folder each session's files are made under, inside the app's export cache.
 */
internal class TransferController(
    private val files: TransferFiles,
    private val servers: TransferServers,
    private val workRoot: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val lock = Any()
    private val state = MutableStateFlow<TransferPhase>(TransferPhase.Idle)
    val phase: StateFlow<TransferPhase> = state.asStateFlow()

    private var job: Job? = null
    private var running: RunningTransfer? = null
    private var folder: File? = null
    private var address: LanAddress? = null
    private var sessionCounter = 0

    private val events = object : LanServerEvents {
        override fun onDownloaded(offer: LanOffer, downloads: Int) {
            synchronized(lock) {
                val serving = state.value as? TransferPhase.Serving ?: return
                state.value = serving.copy(downloads = downloads)
            }
        }

        override fun onStopped(reason: LanStopReason) {
            finish(reason.toEnd())
        }
    }

    /** True while preparing or serving. */
    val isActive: Boolean
        get() = state.value.let { it is TransferPhase.Preparing || it is TransferPhase.Serving }

    /**
     * Exports [documents] and starts the server on [wifi]. With no Wi-Fi address it ends at once with [TransferEnd.NO_WIFI], and
     * no server is made. Ignored while a session is already preparing or serving.
     */
    fun start(wifi: LanAddress?, documents: List<DocumentId>) {
        synchronized(lock) {
            if (isActive || documents.isEmpty()) return
            if (wifi == null) {
                state.value = TransferPhase.Ended(TransferEnd.NO_WIFI)
                return
            }
            sessionCounter++
            val dir = File(workRoot, "session-$sessionCounter-${System.nanoTime()}")
            folder = dir
            address = wifi
            state.value = TransferPhase.Preparing
            job = scope.launch { run(wifi, documents, dir) }
        }
    }

    private suspend fun run(wifi: LanAddress, documents: List<DocumentId>, dir: File) {
        var served = false
        try {
            val offers = try {
                withContext(io) {
                    // What a session the process died in left behind goes first: only one session runs at a time.
                    workRoot.listFiles().orEmpty().forEach { it.deleteRecursively() }
                    dir.mkdirs()
                    files.prepare(documents, dir)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w(TAG, "Export failed: ${failure.javaClass.simpleName}")
                emptyList()
            }
            if (offers.isEmpty()) {
                finish(TransferEnd.EXPORT_FAILED)
                return
            }
            // The server is kept as soon as it is bound. A stop that lands while it starts cancels the wait for it, and the bound server
            // must still be stopped: it holds its PIN and login page until it is idle, and the stop has already been answered.
            var bound: RunningTransfer? = null
            val server = try {
                withContext(io) { servers.start(wifi, offers, events).also { bound = it } }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable + io) { bound?.stop() }
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w(TAG, "Server did not start: ${failure.javaClass.simpleName}")
                finish(TransferEnd.START_FAILED)
                return
            }
            synchronized(lock) {
                if (state.value != TransferPhase.Preparing) {
                    // Stopped while the files were being made: the server never shows.
                    server.stop()
                    return
                }
                running = server
                served = true
                state.value = TransferPhase.Serving(
                    url = server.endpoint.url,
                    pin = server.endpoint.pin,
                    fingerprint = server.endpoint.fingerprint,
                    offered = offers.map { it.title },
                    downloads = 0,
                    skipped = documents.size - offers.size,
                )
            }
        } finally {
            if (!served) withContext(NonCancellable + io) { dir.deleteRecursively() }
        }
    }

    /** Back to choosing once the person has read why the last session ended. */
    fun dismiss() {
        synchronized(lock) {
            if (state.value is TransferPhase.Ended) state.value = TransferPhase.Idle
        }
    }

    /** The person pressed Stop, or the screen left. Nothing happens when no session is running. */
    fun stop() {
        finish(TransferEnd.STOPPED)
    }

    /**
     * The Wi-Fi address now, or null with no Wi-Fi. A session on another address, or on none, ends: the server's socket is bound
     * to an address the phone no longer has, and the computer could no longer reach it.
     */
    fun onWifi(current: LanAddress?) {
        val serving = synchronized(lock) { if (isActive) address else null } ?: return
        if (current != serving) finish(TransferEnd.WIFI_LOST)
    }

    /** Ends the session for [reason]: stops the server and deletes the session's files. Every way out comes here, once. */
    private fun finish(reason: TransferEnd) {
        val (server, dir) = synchronized(lock) {
            if (!isActive) return
            state.value = TransferPhase.Ended(reason)
            val taken = running to folder
            running = null
            folder = null
            address = null
            job?.cancel()
            job = null
            taken
        }
        // The state already says Ended, so the server's own onStopped (which a stop() calls) finds nothing to do.
        runCatching { server?.stop() }
        if (dir != null) scope.launch(NonCancellable + io) { dir.deleteRecursively() }
        OsLog.i(TAG, "Ended: $reason")
    }

    private fun LanStopReason.toEnd(): TransferEnd = when (this) {
        LanStopReason.STOPPED -> TransferEnd.STOPPED
        LanStopReason.IDLE -> TransferEnd.IDLE
        LanStopReason.TIME_LIMIT -> TransferEnd.TIME_LIMIT
        LanStopReason.TOO_MANY_PINS -> TransferEnd.TOO_MANY_PINS
    }

    private companion object {
        const val TAG = "Transfer"
    }
}
