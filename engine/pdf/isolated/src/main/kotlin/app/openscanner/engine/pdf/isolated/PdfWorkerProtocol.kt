// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.ParcelFileDescriptor
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest

/**
 * Supplies the read-only descriptor of one PDF. The descriptor is the only thing that crosses the process boundary: the worker never
 * receives a path, and never opens anything by name. Called once, by the transport, when the open request is sent; a provider that
 * throws (the file is gone, or a content provider refused) makes that open fail as unreadable.
 */
typealias DescriptorProvider = () -> ParcelFileDescriptor

/**
 * What the app asks the worker for (phase 4.5). Every request carries an id, so a reply is matched to the call that made it, and a
 * [Cancel] can name the call it stops. Document handles are the worker's own numbers and mean nothing outside its process.
 */
sealed interface PdfWorkerRequest {
    val requestId: Int

    /**
     * Opens the PDF the descriptor reads, with [password] when the document is encrypted (phase 4.5 with the password flow of 3.2: the
     * password crosses the wire in this request and nowhere else). The worker replies [PdfWorkerReply.Opened] or [PdfWorkerReply.Failed].
     */
    data class Open(
        override val requestId: Int,
        val descriptor: DescriptorProvider,
        val password: String? = null,
    ) : PdfWorkerRequest {
        /** Never prints the password: a request that reaches a log or a debugger shows only whether one was given. */
        override fun toString(): String = "Open(requestId=$requestId, passwordGiven=${password != null})"
    }

    data class PageSize(override val requestId: Int, val handle: Long, val page: Int) : PdfWorkerRequest

    /** The sizes of [count] pages from page [from] on, in one call (A7-021). The worker refuses a window it cannot answer whole. */
    data class PageSizes(override val requestId: Int, val handle: Long, val from: Int, val count: Int) : PdfWorkerRequest

    data class PageLabel(override val requestId: Int, val handle: Long, val page: Int) : PdfWorkerRequest

    data class Outline(override val requestId: Int, val handle: Long) : PdfWorkerRequest

    data class Links(override val requestId: Int, val handle: Long, val page: Int) : PdfWorkerRequest

    data class PageText(override val requestId: Int, val handle: Long, val page: Int) : PdfWorkerRequest

    data class Render(override val requestId: Int, val handle: Long, val tile: TileRequest) : PdfWorkerRequest

    data class Close(override val requestId: Int, val handle: Long) : PdfWorkerRequest
}

/** The worker's answer to one request. [Failed] carries a reason the app can act on; the worker never sends a stack trace. */
sealed interface PdfWorkerReply {
    data class Opened(val handle: Long, val pageCount: Int) : PdfWorkerReply

    data class Size(val width: Float, val height: Float) : PdfWorkerReply

    /** The sizes of a [PdfWorkerRequest.PageSizes] window, in page order. */
    data class Sizes(val sizes: List<PdfSize>) : PdfWorkerReply

    data class Label(val text: String) : PdfWorkerReply

    data class OutlineItems(val items: List<PdfOutlineItem>) : PdfWorkerReply

    data class LinkList(val links: List<PdfLink>) : PdfWorkerReply

    data class Text(val text: PdfPageText) : PdfWorkerReply

    /** A rendered tile, or null when the page could not be drawn (the same meaning as [app.openscanner.engine.pdf.viewer.PdfDocument.renderTile]). */
    data class Tile(val tile: RenderedTile?) : PdfWorkerReply

    data object Closed : PdfWorkerReply

    data class Failed(val failure: PdfWorkerFailure, val message: String = failure.name) : PdfWorkerReply
}

/** Why the worker could not answer. [PARSER_ERROR] is the catch-all for anything the parser threw. */
enum class PdfWorkerFailure {
    PASSWORD_REQUIRED,
    WRONG_PASSWORD,
    UNREADABLE,
    NO_PAGES,
    PARSER_ERROR,
    UNKNOWN_DOCUMENT,
    TOO_MANY_DOCUMENTS,
    CANCELLED,
    BAD_REQUEST,

    /** The answer was too large for one message (a very long outline). The app is told at once, not left to time out. */
    REPLY_TOO_LARGE,
}

/** The worker process died (or never started) while a call was in flight. The app reports the file as unsafe to open. */
class PdfWorkerDiedException(message: String = "The PDF worker stopped") : Exception(message)

/** The worker did not answer within the call's watchdog. The worker is stopped, and the file is reported as unsafe to open. */
class PdfWorkerTimeoutException(message: String = "The PDF worker did not answer in time") : Exception(message)

/** A call was made on a document whose worker is gone; the document must be closed and reopened. */
class PdfWorkerLostException(message: String = "The PDF worker that held this document is gone") : Exception(message)

/** The watchdog limits, in milliseconds, for each kind of call (FR-UX-006 applies: a stuck parser must not stall the app for long). */
data class PdfWorkerTimeouts(
    val open: Long = 15_000L,
    val query: Long = 5_000L,
    val render: Long = 10_000L,
) {
    init {
        require(open > 0 && query > 0 && render > 0) { "Every watchdog needs a positive limit" }
    }
}

/** The worker process name suffix, shared by the manifest and by the app's Application class (see [PdfParseProcess]). */
object PdfParseProcess {
    /** The manifest names the worker's process `:pdfparse`, so the full name is the package name followed by this. */
    const val NAME_SUFFIX: String = ":pdfparse"

    /**
     * True when [processName] is the worker's process, so the Application can skip the startup that only the app needs.
     *
     * An isolated process is named `<package>:pdfparse:<service class>` (seen on API 36), not `<package>:pdfparse`, so the suffix is
     * matched as a whole `:`-separated part of the name rather than as its end.
     */
    fun isWorkerProcess(processName: String?): Boolean =
        processName != null && (processName.endsWith(NAME_SUFFIX) || processName.contains("$NAME_SUFFIX:"))
}
