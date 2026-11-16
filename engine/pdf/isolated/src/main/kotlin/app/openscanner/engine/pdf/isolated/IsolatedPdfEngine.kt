// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSource
import java.io.IOException

/**
 * Reads PDFs from external sources in the isolated worker process (FR-SEC-013, phase 4.5).
 *
 * This is the engine the external-open path routes through: a file from another app, a share, a drop or a recent external file arrives
 * as a descriptor, and a malformed or hostile PDF can stop the worker without stopping the app. Documents the library owns keep using the
 * in-process engine (`app`'s routing engine sends each source to the right one).
 *
 * Only a read-only descriptor crosses the process boundary, never a path. A password crosses in the open request and nowhere else.
 * Whether the worker is up, down or restarting is invisible to the caller, except that an unreadable or unstable file reports
 * [PdfOpenFailure.UNSAFE] and the app keeps running.
 */
class IsolatedPdfEngine internal constructor(
    private val connection: PdfWorkerConnection,
) : PdfEngine {
    /** The engine for the worker that [linkFactory] reaches. The app builds it with the Android link; a test builds it with a fake. */
    constructor(
        linkFactory: PdfWorkerLinkFactory,
        timeouts: PdfWorkerTimeouts = PdfWorkerTimeouts(),
    ) : this(PdfWorkerConnection(linkFactory, timeouts))

    /**
     * Opens [source] in the worker. A file is opened by a descriptor the app makes for it. A descriptor (what an external document is
     * given as) is duplicated here, so the caller may close its own copy as soon as this returns, as [PdfSource.Descriptor] promises.
     *
     * Throws [PdfOpenException]: with the worker's reason when it refuses the file (including [PdfOpenFailure.PASSWORD_REQUIRED] and
     * [PdfOpenFailure.WRONG_PASSWORD]), and [PdfOpenFailure.UNSAFE] when it died, timed out, or answered something unexpected.
     */
    override suspend fun open(source: PdfSource, password: String?): PdfDocument = when (source) {
        is PdfSource.FilePath -> {
            openDescriptor(
                descriptor = { ParcelFileDescriptor.open(source.path, ParcelFileDescriptor.MODE_READ_ONLY) },
                password = password,
            )
        }

        is PdfSource.Descriptor -> {
            val copy = try {
                ParcelFileDescriptor.fromFd(source.fd)
            } catch (unreadable: IOException) {
                throw PdfOpenException(PdfOpenFailure.UNREADABLE, "The file cannot be read")
            }
            try {
                openDescriptor(descriptor = { copy }, password = password)
            } finally {
                // The worker's transport closes the copy after sending; closing it again here is a no-op, and covers a send that never happened.
                runCatching { copy.close() }
            }
        }
    }

    /**
     * Opens the PDF that [descriptor] supplies, with [password] when the document is encrypted. The provider is called once, by the
     * transport, when the open is sent; the descriptor it returns is closed by the transport after the worker has received it.
     */
    suspend fun openDescriptor(descriptor: DescriptorProvider, password: String? = null): PdfDocument {
        val opened = try {
            connection.open { requestId -> PdfWorkerRequest.Open(requestId, descriptor, password) }
        } catch (died: PdfWorkerDiedException) {
            throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker stopped while opening the file")
        } catch (timeout: PdfWorkerTimeoutException) {
            throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker did not open the file in time")
        } catch (gone: RemoteException) {
            // A call to the worker's binder that fails is the worker going away, as a death is (A7b-021).
            throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker stopped while opening the file")
        } catch (unreadable: IOException) {
            // A file or descriptor the app could not read is an unreadable file to the caller, not a raw I/O error (A7b-021).
            throw PdfOpenException(PdfOpenFailure.UNREADABLE, "The file cannot be read")
        }
        return when (val reply = opened.reply) {
            is PdfWorkerReply.Opened -> IsolatedPdfDocument(connection, opened.epoch, reply.handle, reply.pageCount)
            is PdfWorkerReply.Failed -> throw PdfOpenException(reply.failure.toOpenFailure(), reply.message)
            else -> throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker answered with ${reply::class.simpleName}")
        }
    }

    /** Stops the worker if one is running. Documents still open on it report themselves lost from then on. */
    fun shutdown() {
        connection.close()
    }

    private fun PdfWorkerFailure.toOpenFailure(): PdfOpenFailure = when (this) {
        PdfWorkerFailure.PASSWORD_REQUIRED -> PdfOpenFailure.PASSWORD_REQUIRED

        PdfWorkerFailure.WRONG_PASSWORD -> PdfOpenFailure.WRONG_PASSWORD

        PdfWorkerFailure.UNREADABLE -> PdfOpenFailure.UNREADABLE

        PdfWorkerFailure.NO_PAGES -> PdfOpenFailure.NO_PAGES

        PdfWorkerFailure.TOO_MANY_DOCUMENTS -> PdfOpenFailure.UNREADABLE

        PdfWorkerFailure.PARSER_ERROR, PdfWorkerFailure.UNKNOWN_DOCUMENT, PdfWorkerFailure.CANCELLED,
        PdfWorkerFailure.BAD_REQUEST, PdfWorkerFailure.REPLY_TOO_LARGE,
        -> PdfOpenFailure.UNSAFE
    }
}
