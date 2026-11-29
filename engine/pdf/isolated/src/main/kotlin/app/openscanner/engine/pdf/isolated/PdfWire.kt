// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.os.TransactionTooLargeException
import android.system.OsConstants
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * The wire format between the app and the worker (phase 4.5): a Messenger carries small values in a Bundle, and anything large goes
 * through shared memory, because a Binder transaction is capped near 1 MB and one rendered tile can be several megabytes.
 *
 * Only a read-only descriptor crosses the boundary in: the PDF itself is never sent as bytes. Shared memory crosses back, and the
 * sender closes its end once the message is on the wire, so the receiver owns the only live copy.
 */
internal object PdfWire {
    const val MSG_REQUEST = 1
    const val MSG_REPLY = 2
    const val MSG_CANCEL = 3
    const val MSG_SHUTDOWN = 4

    /** Request operations, in `arg2` of a [MSG_REQUEST]. */
    const val OP_OPEN = 1
    const val OP_PAGE_SIZE = 2
    const val OP_PAGE_LABEL = 3
    const val OP_OUTLINE = 4
    const val OP_LINKS = 5
    const val OP_PAGE_TEXT = 6
    const val OP_RENDER = 7
    const val OP_CLOSE = 8
    const val OP_PAGE_SIZES = 9

    /** Reply kinds, in `arg2` of a [MSG_REPLY]. */
    const val RE_OPENED = 1
    const val RE_SIZE = 2
    const val RE_LABEL = 3
    const val RE_OUTLINE = 4
    const val RE_LINKS = 5
    const val RE_TEXT = 6
    const val RE_TILE = 7
    const val RE_CLOSED = 8
    const val RE_FAILED = 9
    const val RE_SIZES = 10

    private const val K_FD = "fd"
    private const val K_PASSWORD = "password"
    private const val K_HANDLE = "handle"
    private const val K_PAGE = "page"
    private const val K_SCALE = "scale"
    private const val K_LEFT = "left"
    private const val K_TOP = "top"
    private const val K_WIDTH = "width"
    private const val K_HEIGHT = "height"
    private const val K_PAGE_COUNT = "pageCount"
    private const val K_SIZES = "sizes"
    private const val K_TEXT = "text"
    private const val K_ITEMS = "items"
    private const val K_COUNT = "count"
    private const val K_BULK = "bulk"
    private const val K_BULK_SIZE = "bulkSize"

    /** The bytes themselves, on Android 8.0, which has no [SharedMemory] (it came in 8.1). */
    private const val K_BULK_BYTES = "bulkBytes"
    private const val K_FAILURE = "failure"
    private const val K_MESSAGE = "message"
    private const val K_WIDTH_PT = "widthPt"
    private const val K_HEIGHT_PT = "heightPt"
    private const val K_TARGET = "target"
    private const val K_HAS_TILE = "hasTile"
    private const val K_TARGET_PAGE = "targetPage"
    private const val K_TARGET_URI = "targetUri"
    private const val K_DEPTH = "depth"
    private const val K_TITLE = "title"
    private const val K_LEFT_PT = "l"
    private const val K_TOP_PT = "t"
    private const val K_RIGHT_PT = "r"
    private const val K_BOTTOM_PT = "b"

    private const val TARGET_NONE = 0
    private const val TARGET_PAGE = 1
    private const val TARGET_EXTERNAL = 2

    /** Shared memory is named for diagnostics only. */
    private const val MEMORY_NAME = "pdf-worker"

    /** One character in a page text block: its code point (4 bytes) and its box (four floats, 16 bytes). */
    private const val CHARACTER_BYTES = 20

    /** A request on the wire. The descriptor (for an open) is the one parcel the message carries apart from numbers. */
    fun requestMessage(request: PdfWorkerRequest, replyTo: Messenger, descriptor: ParcelFileDescriptor?): Message {
        val message = Message.obtain(null, MSG_REQUEST, request.requestId, operationOf(request))
        message.data = requestBundle(request, descriptor)
        message.replyTo = replyTo
        return message
    }

    fun cancelMessage(requestId: Int): Message = Message.obtain(null, MSG_CANCEL, requestId, 0)

    fun shutdownMessage(): Message = Message.obtain(null, MSG_SHUTDOWN, 0, 0)

    /** The request a [MSG_REQUEST] carries, or null when it is malformed. On the worker side. */
    @Suppress("DEPRECATION")
    fun decodeRequest(message: Message): PdfWorkerRequest? {
        val data = message.data ?: return null
        val id = message.arg1
        return when (message.arg2) {
            OP_OPEN -> {
                val descriptor = data.getParcelable<ParcelFileDescriptor>(K_FD) ?: return null
                PdfWorkerRequest.Open(id, { descriptor }, data.getString(K_PASSWORD))
            }

            OP_PAGE_SIZE -> {
                PdfWorkerRequest.PageSize(id, data.getLong(K_HANDLE), data.getInt(K_PAGE))
            }

            OP_PAGE_SIZES -> {
                PdfWorkerRequest.PageSizes(id, data.getLong(K_HANDLE), data.getInt(K_PAGE), data.getInt(K_COUNT))
            }

            OP_PAGE_LABEL -> {
                PdfWorkerRequest.PageLabel(id, data.getLong(K_HANDLE), data.getInt(K_PAGE))
            }

            OP_OUTLINE -> {
                PdfWorkerRequest.Outline(id, data.getLong(K_HANDLE))
            }

            OP_LINKS -> {
                PdfWorkerRequest.Links(id, data.getLong(K_HANDLE), data.getInt(K_PAGE))
            }

            OP_PAGE_TEXT -> {
                PdfWorkerRequest.PageText(id, data.getLong(K_HANDLE), data.getInt(K_PAGE))
            }

            OP_RENDER -> {
                PdfWorkerRequest.Render(
                    id,
                    data.getLong(K_HANDLE),
                    TileRequest(
                        page = data.getInt(K_PAGE),
                        scale = data.getFloat(K_SCALE),
                        left = data.getInt(K_LEFT),
                        top = data.getInt(K_TOP),
                        width = data.getInt(K_WIDTH),
                        height = data.getInt(K_HEIGHT),
                    ),
                )
            }

            OP_CLOSE -> {
                PdfWorkerRequest.Close(id, data.getLong(K_HANDLE))
            }

            else -> {
                null
            }
        }
    }

    /** A reply on the wire, with the shared memory it carries (null when it carries none), which the sender closes after sending. */
    class Encoded(val message: Message, val memory: Closeable?)

    fun replyMessage(requestId: Int, reply: PdfWorkerReply): Encoded {
        val bundle = Bundle()
        var memory: Closeable? = null
        val kind = when (reply) {
            is PdfWorkerReply.Opened -> {
                bundle.putLong(K_HANDLE, reply.handle)
                bundle.putInt(K_PAGE_COUNT, reply.pageCount)
                RE_OPENED
            }

            is PdfWorkerReply.Size -> {
                bundle.putFloat(K_WIDTH_PT, reply.width)
                bundle.putFloat(K_HEIGHT_PT, reply.height)
                RE_SIZE
            }

            is PdfWorkerReply.Sizes -> {
                // Width and height alternate, page by page: a window of 64 pages is 512 bytes, far under one transaction.
                val flat = FloatArray(2 * reply.sizes.size)
                reply.sizes.forEachIndexed { index, size ->
                    flat[2 * index] = size.width
                    flat[2 * index + 1] = size.height
                }
                bundle.putFloatArray(K_SIZES, flat)
                RE_SIZES
            }

            is PdfWorkerReply.Label -> {
                bundle.putString(K_TEXT, reply.text)
                RE_LABEL
            }

            is PdfWorkerReply.OutlineItems -> {
                bundle.putParcelableArrayList(K_ITEMS, ArrayList(reply.items.map(::outlineBundle)))
                RE_OUTLINE
            }

            is PdfWorkerReply.LinkList -> {
                bundle.putParcelableArrayList(K_ITEMS, ArrayList(reply.links.map(::linkBundle)))
                RE_LINKS
            }

            is PdfWorkerReply.Text -> {
                memory = putBulk(bundle, textBytes(reply.text))
                bundle.putInt(K_COUNT, reply.text.size)
                RE_TEXT
            }

            is PdfWorkerReply.Tile -> {
                val tile = reply.tile
                if (tile != null) {
                    bundle.putInt(K_WIDTH, tile.width)
                    bundle.putInt(K_HEIGHT, tile.height)
                    memory = putBulk(bundle, tile.rgba)
                    bundle.putBoolean(K_HAS_TILE, true)
                } else {
                    bundle.putBoolean(K_HAS_TILE, false)
                }
                RE_TILE
            }

            PdfWorkerReply.Closed -> {
                RE_CLOSED
            }

            is PdfWorkerReply.Failed -> {
                bundle.putString(K_FAILURE, reply.failure.name)
                bundle.putString(K_MESSAGE, reply.message)
                RE_FAILED
            }
        }
        val message = Message.obtain(null, MSG_REPLY, requestId, kind)
        message.data = bundle
        return Encoded(message, memory)
    }

    /** A reply the worker sent. Throws when the message is not one this app build can read; the caller treats that as a failure. */
    @Suppress("DEPRECATION")
    fun decodeReply(message: Message): PdfWorkerReply {
        val data = message.data ?: throw IllegalArgumentException("A reply without data")
        return when (message.arg2) {
            RE_OPENED -> {
                PdfWorkerReply.Opened(data.getLong(K_HANDLE), data.getInt(K_PAGE_COUNT))
            }

            RE_SIZE -> {
                PdfWorkerReply.Size(data.getFloat(K_WIDTH_PT), data.getFloat(K_HEIGHT_PT))
            }

            RE_SIZES -> {
                val flat = data.getFloatArray(K_SIZES) ?: FloatArray(0)
                PdfWorkerReply.Sizes(List(flat.size / 2) { PdfSize(flat[2 * it], flat[2 * it + 1]) })
            }

            RE_LABEL -> {
                PdfWorkerReply.Label(data.getString(K_TEXT).orEmpty())
            }

            RE_OUTLINE -> {
                PdfWorkerReply.OutlineItems(
                    data.getParcelableArrayList<Bundle>(K_ITEMS).orEmpty().map(::outlineFrom),
                )
            }

            RE_LINKS -> {
                PdfWorkerReply.LinkList(
                    data.getParcelableArrayList<Bundle>(K_ITEMS).orEmpty().map(::linkFrom),
                )
            }

            RE_TEXT -> {
                PdfWorkerReply.Text(textFrom(readBulk(data), data.getInt(K_COUNT)))
            }

            RE_TILE -> {
                if (data.getBoolean(K_HAS_TILE)) {
                    val width = data.getInt(K_WIDTH)
                    val height = data.getInt(K_HEIGHT)
                    PdfWorkerReply.Tile(RenderedTile(width, height, readBulk(data)))
                } else {
                    PdfWorkerReply.Tile(null)
                }
            }

            RE_CLOSED -> {
                PdfWorkerReply.Closed
            }

            RE_FAILED -> {
                PdfWorkerReply.Failed(
                    failure = enumValueOf<PdfWorkerFailure>(data.getString(K_FAILURE).orEmpty()),
                    message = data.getString(K_MESSAGE).orEmpty(),
                )
            }

            else -> {
                throw IllegalArgumentException("An unknown reply kind ${message.arg2}")
            }
        }
    }

    private fun operationOf(request: PdfWorkerRequest): Int = when (request) {
        is PdfWorkerRequest.Open -> OP_OPEN
        is PdfWorkerRequest.PageSize -> OP_PAGE_SIZE
        is PdfWorkerRequest.PageSizes -> OP_PAGE_SIZES
        is PdfWorkerRequest.PageLabel -> OP_PAGE_LABEL
        is PdfWorkerRequest.Outline -> OP_OUTLINE
        is PdfWorkerRequest.Links -> OP_LINKS
        is PdfWorkerRequest.PageText -> OP_PAGE_TEXT
        is PdfWorkerRequest.Render -> OP_RENDER
        is PdfWorkerRequest.Close -> OP_CLOSE
    }

    private fun requestBundle(request: PdfWorkerRequest, descriptor: ParcelFileDescriptor?): Bundle {
        val bundle = Bundle()
        when (request) {
            is PdfWorkerRequest.Open -> {
                if (descriptor != null) bundle.putParcelable(K_FD, descriptor)
                // The password is sent only in this request, and only when the viewer has one to try.
                request.password?.let { bundle.putString(K_PASSWORD, it) }
            }

            is PdfWorkerRequest.PageSize -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.page)
            }

            is PdfWorkerRequest.PageSizes -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.from)
                bundle.putInt(K_COUNT, request.count)
            }

            is PdfWorkerRequest.PageLabel -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.page)
            }

            is PdfWorkerRequest.Outline -> {
                bundle.putLong(K_HANDLE, request.handle)
            }

            is PdfWorkerRequest.Links -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.page)
            }

            is PdfWorkerRequest.PageText -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.page)
            }

            is PdfWorkerRequest.Render -> {
                bundle.putLong(K_HANDLE, request.handle)
                bundle.putInt(K_PAGE, request.tile.page)
                bundle.putFloat(K_SCALE, request.tile.scale)
                bundle.putInt(K_LEFT, request.tile.left)
                bundle.putInt(K_TOP, request.tile.top)
                bundle.putInt(K_WIDTH, request.tile.width)
                bundle.putInt(K_HEIGHT, request.tile.height)
            }

            is PdfWorkerRequest.Close -> {
                bundle.putLong(K_HANDLE, request.handle)
            }
        }
        return bundle
    }

    /**
     * Writes [bytes] into shared memory, read-only from the moment it is written. The caller closes the result after sending.
     *
     * Android 8.0 (API 26) has no [SharedMemory], so there the bytes ride in the bundle itself and null is returned. A reply too
     * large for one transaction then fails with [TransactionTooLargeException], which [send] turns into a failure the app is told of.
     */
    private fun putBulk(bundle: Bundle, bytes: ByteArray): Closeable? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            bundle.putByteArray(K_BULK_BYTES, bytes)
            return null
        }
        val memory = SharedMemory.create(MEMORY_NAME, bytes.size.coerceAtLeast(1))
        val buffer = try {
            memory.mapReadWrite()
        } catch (unmappable: Exception) {
            memory.close()
            throw unmappable
        }
        try {
            buffer.put(bytes)
        } finally {
            SharedMemory.unmap(buffer)
        }
        memory.setProtect(OsConstants.PROT_READ)
        bundle.putParcelable(K_BULK, memory)
        bundle.putInt(K_BULK_SIZE, bytes.size)
        return memory
    }

    /** Reads the shared memory a reply carries, and closes it: the receiver owns it from here. */
    @Suppress("DEPRECATION")
    private fun readBulk(bundle: Bundle): ByteArray {
        bundle.getByteArray(K_BULK_BYTES)?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return ByteArray(0)
        val memory = bundle.getParcelable<SharedMemory>(K_BULK) ?: return ByteArray(0)
        try {
            val size = bundle.getInt(K_BULK_SIZE)
            val buffer = memory.mapReadOnly()
            try {
                return ByteArray(size).also { buffer.get(it) }
            } finally {
                SharedMemory.unmap(buffer)
            }
        } finally {
            memory.close()
        }
    }

    /**
     * Page text in one block: the code points (ints), the character boxes (four floats each), then the picture boxes (a count and
     * four floats each), then the bold flags (a count, which is zero or the character count, and one byte each). The pictures and
     * bold flags are what reflow uses to find figures and headings, so a file opened through the worker loses neither.
     */
    internal fun textBytes(text: PdfPageText): ByteArray {
        val count = text.size
        val bold = if (text.bold.isEmpty()) 0 else count
        val buffer = ByteBuffer.allocate(count * 4 + count * 16 + 4 + text.images.size * 16 + 4 + bold)
        text.codePoints.forEach { buffer.putInt(it) }
        text.boxes.forEach { buffer.putFloat(it) }
        buffer.putInt(text.images.size)
        text.images.forEach { image ->
            buffer.putFloat(image.left)
            buffer.putFloat(image.top)
            buffer.putFloat(image.right)
            buffer.putFloat(image.bottom)
        }
        buffer.putInt(bold)
        if (bold > 0) text.bold.forEach { buffer.put(if (it) 1 else 0) }
        return buffer.array()
    }

    /** The page text [textBytes] wrote for [count] characters. A block that ends after the boxes has no pictures and no bold. */
    internal fun textFrom(bytes: ByteArray, count: Int): PdfPageText {
        if (count == 0 && bytes.size < 4) return PdfPageText.EMPTY
        // The code points and boxes are checked against the block before anything is allocated for them, so a damaged count cannot
        // ask for an array the block cannot fill (a code point and a box are 20 bytes a character).
        require(count >= 0 && count.toLong() * CHARACTER_BYTES <= bytes.size) { "A page text block shorter than its characters" }
        val buffer = ByteBuffer.wrap(bytes)
        val codePoints = IntArray(count) { buffer.getInt() }
        val boxes = FloatArray(count * 4) { buffer.getFloat() }
        val images = if (buffer.remaining() >= 4) {
            val pictures = buffer.getInt()
            require(pictures >= 0 && pictures.toLong() * 16 <= buffer.remaining()) { "A page text block with a bad picture count" }
            List(pictures) { PdfRect(buffer.getFloat(), buffer.getFloat(), buffer.getFloat(), buffer.getFloat()) }
        } else {
            emptyList()
        }
        val bold = if (buffer.remaining() >= 4) {
            val flags = buffer.getInt()
            require(flags == 0 || (flags == count && flags <= buffer.remaining())) { "A page text block with a bad bold count" }
            BooleanArray(flags) { buffer.get() != 0.toByte() }
        } else {
            BooleanArray(0)
        }
        if (count == 0 && images.isEmpty()) return PdfPageText.EMPTY
        return PdfPageText(codePoints, boxes, images, bold)
    }

    private fun outlineBundle(item: PdfOutlineItem): Bundle = Bundle().apply {
        putString(K_TITLE, item.title)
        putInt(K_DEPTH, item.depth)
        putTarget(this, item.target)
    }

    private fun outlineFrom(bundle: Bundle): PdfOutlineItem = PdfOutlineItem(
        title = bundle.getString(K_TITLE).orEmpty(),
        depth = bundle.getInt(K_DEPTH),
        target = targetFrom(bundle),
    )

    private fun linkBundle(link: PdfLink): Bundle = Bundle().apply {
        putFloat(K_LEFT_PT, link.bounds.left)
        putFloat(K_TOP_PT, link.bounds.top)
        putFloat(K_RIGHT_PT, link.bounds.right)
        putFloat(K_BOTTOM_PT, link.bounds.bottom)
        putTarget(this, link.target)
    }

    private fun linkFrom(bundle: Bundle): PdfLink = PdfLink(
        bounds = PdfRect(
            left = bundle.getFloat(K_LEFT_PT),
            top = bundle.getFloat(K_TOP_PT),
            right = bundle.getFloat(K_RIGHT_PT),
            bottom = bundle.getFloat(K_BOTTOM_PT),
        ),
        target = requireNotNull(targetFrom(bundle)) { "A link without a target" },
    )

    private fun putTarget(bundle: Bundle, target: PdfLinkTarget?) {
        when (target) {
            null -> {
                bundle.putInt(K_TARGET, TARGET_NONE)
            }

            is PdfLinkTarget.Page -> {
                bundle.putInt(K_TARGET, TARGET_PAGE)
                bundle.putInt(K_TARGET_PAGE, target.index)
            }

            is PdfLinkTarget.External -> {
                bundle.putInt(K_TARGET, TARGET_EXTERNAL)
                bundle.putString(K_TARGET_URI, target.uri)
            }
        }
    }

    private fun targetFrom(bundle: Bundle): PdfLinkTarget? = when (bundle.getInt(K_TARGET)) {
        TARGET_PAGE -> PdfLinkTarget.Page(bundle.getInt(K_TARGET_PAGE))
        TARGET_EXTERNAL -> PdfLinkTarget.External(bundle.getString(K_TARGET_URI).orEmpty())
        else -> null
    }
}

/** The looper every reply is read on, so decoding a tile never runs on the main thread. */
internal object PdfWireReplies {
    val looper: Looper by lazy {
        android.os.HandlerThread("pdf-worker-replies").apply { start() }.looper
    }
}

/**
 * The worker's end of the wire: turns messages into [PdfWorkerHost] calls and sends the replies back to the Messenger each request came
 * with. It runs on the worker's own looper, so a stuck call never blocks the message that would stop it.
 */
class PdfWorkerServer(
    private val host: PdfWorkerHost,
    private val onShutdown: () -> Unit,
) {
    fun handler(looper: Looper): Handler = Handler(looper) { message ->
        dispatch(message)
        true
    }

    private fun dispatch(message: Message) {
        when (message.what) {
            PdfWire.MSG_REQUEST -> {
                val replyTo = message.replyTo ?: return
                val requestId = message.arg1
                val request = PdfWire.decodeRequest(message)
                if (request == null) {
                    send(replyTo, requestId, PdfWorkerReply.Failed(PdfWorkerFailure.BAD_REQUEST, "The request could not be read"))
                } else {
                    host.submit(requestId, request) { reply -> send(replyTo, requestId, reply) }
                }
            }

            PdfWire.MSG_CANCEL -> {
                host.cancel(message.arg1)
            }

            PdfWire.MSG_SHUTDOWN -> {
                onShutdown()
            }

            else -> {
                Unit
            }
        }
    }

    private fun send(to: Messenger, requestId: Int, reply: PdfWorkerReply) {
        val encoded = try {
            PdfWire.replyMessage(requestId, reply)
        } catch (unmade: Exception) {
            // The reply could not be made, for instance when shared memory was refused. An exception here would end the worker's
            // coroutine, so the app is told instead; a failure carries no memory, so it cannot fail the same way.
            if (reply !is PdfWorkerReply.Failed) {
                send(to, requestId, PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR, "The reply could not be made"))
            }
            return
        }
        try {
            to.send(encoded.message)
        } catch (tooLarge: TransactionTooLargeException) {
            // A Bundle reply (a very long outline, say) can exceed one binder transaction. Dropping it would leave the app
            // waiting until its watchdog stopped the worker, and every document on it with it, so the app is told at once
            // instead. A failure always fits.
            send(to, requestId, PdfWorkerReply.Failed(PdfWorkerFailure.REPLY_TOO_LARGE, "The reply is too large to send"))
        } catch (gone: RemoteException) {
            // The app stopped listening (its screen closed, or it was killed). Nothing is waiting for this reply.
        } finally {
            encoded.memory?.close()
        }
    }
}
