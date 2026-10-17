// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import java.io.File

/**
 * Reads PDFs from external sources in the isolated worker process (FR-SEC-013, phase 4.5).
 *
 * This is the engine boundary the external-open path routes through: a file from another app, a share, or a drop goes here, and a
 * malformed or hostile PDF can stop the worker without stopping the app. Internal documents (the library's own copies) keep using the
 * in-process engine, which is faster and needs no copy of the file.
 *
 * The file arrives as a read-only [android.os.ParcelFileDescriptor] and nothing else; the worker never receives a path. Whether the
 * worker is up, down or restarting is invisible to the caller, except that an unreadable or unstable file reports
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

    override suspend fun open(file: File): PdfDocument =
        openDescriptor { android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }

    /**
     * Opens the PDF that [descriptor] supplies. The provider is called once, by the transport, when the open is sent; the descriptor is
     * closed by the transport after the worker has received it, so the caller hands over ownership and keeps nothing.
     *
     * Throws [PdfOpenException] when the worker refuses the file, and [PdfOpenFailure.UNSAFE] when it died, timed out or answered
     * something unexpected while opening.
     */
    suspend fun openDescriptor(descriptor: DescriptorProvider): PdfDocument {
        val opened = try {
            connection.open { requestId -> PdfWorkerRequest.Open(requestId, descriptor) }
        } catch (died: PdfWorkerDiedException) {
            throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker stopped while opening the file")
        } catch (timeout: PdfWorkerTimeoutException) {
            throw PdfOpenException(PdfOpenFailure.UNSAFE, "The PDF worker did not open the file in time")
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
        PdfWorkerFailure.UNREADABLE -> PdfOpenFailure.UNREADABLE
        PdfWorkerFailure.NO_PAGES -> PdfOpenFailure.NO_PAGES
        PdfWorkerFailure.TOO_MANY_DOCUMENTS -> PdfOpenFailure.UNREADABLE
        PdfWorkerFailure.PARSER_ERROR, PdfWorkerFailure.UNKNOWN_DOCUMENT, PdfWorkerFailure.CANCELLED, PdfWorkerFailure.BAD_REQUEST ->
            PdfOpenFailure.UNSAFE
    }
}
