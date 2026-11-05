// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.os.Handler
import android.os.Looper
import android.os.Messenger
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertFailsWith

/**
 * The Bundle encoding of requests and replies (phase 4.5), run under Robolectric. Shared memory and the descriptor are not exercised
 * here: Robolectric does not model them, and the device test covers both.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class PdfWireTest {
    private val replyTo = Messenger(Handler(Looper.getMainLooper()))

    private fun roundTrip(reply: PdfWorkerReply): PdfWorkerReply {
        val encoded = PdfWire.replyMessage(requestId = 3, reply = reply)
        assertThat(encoded.message.arg1).isEqualTo(3)
        return PdfWire.decodeReply(encoded.message)
    }

    @Test
    fun `an opened reply keeps its handle and page count`() {
        assertThat(roundTrip(PdfWorkerReply.Opened(handle = 12L, pageCount = 40))).isEqualTo(PdfWorkerReply.Opened(12L, 40))
    }

    @Test
    fun `a size reply keeps both dimensions exactly`() {
        assertThat(roundTrip(PdfWorkerReply.Size(595.5f, 842f))).isEqualTo(PdfWorkerReply.Size(595.5f, 842f))
    }

    @Test
    fun `a window of page sizes keeps every page's width and height in order`() {
        val sizes = listOf(PdfSize(595.5f, 842f), PdfSize(612f, 792f), PdfSize(300f, 400f))

        assertThat(roundTrip(PdfWorkerReply.Sizes(sizes))).isEqualTo(PdfWorkerReply.Sizes(sizes))
    }

    @Test
    fun `a page sizes request keeps its first page and its count`() {
        val message = PdfWire.requestMessage(
            PdfWorkerRequest.PageSizes(requestId = 9, handle = 4L, from = 12, count = 64),
            replyTo = Messenger(Handler(Looper.getMainLooper())),
            descriptor = null,
        )

        assertThat(PdfWire.decodeRequest(message)).isEqualTo(PdfWorkerRequest.PageSizes(9, 4L, 12, 64))
    }

    @Test
    fun `a label reply keeps its text`() {
        assertThat(roundTrip(PdfWorkerReply.Label("A-3"))).isEqualTo(PdfWorkerReply.Label("A-3"))
    }

    @Test
    fun `an outline keeps titles, depths and every kind of target`() {
        val items = listOf(
            PdfOutlineItem("Intro", 0, PdfLinkTarget.Page(4)),
            PdfOutlineItem("Source", 1, PdfLinkTarget.External("https://example.test/a")),
            PdfOutlineItem("Nowhere", 2, null),
        )

        assertThat(roundTrip(PdfWorkerReply.OutlineItems(items))).isEqualTo(PdfWorkerReply.OutlineItems(items))
    }

    @Test
    fun `links keep their boxes and targets`() {
        val links = listOf(
            PdfLink(PdfRect(1f, 2f, 30f, 40f), PdfLinkTarget.Page(0)),
            PdfLink(PdfRect(5f, 6f, 7f, 8f), PdfLinkTarget.External("mailto:a@example.test")),
        )

        assertThat(roundTrip(PdfWorkerReply.LinkList(links))).isEqualTo(PdfWorkerReply.LinkList(links))
    }

    @Test
    fun `a closed reply and a failure both keep their meaning`() {
        assertThat(roundTrip(PdfWorkerReply.Closed)).isEqualTo(PdfWorkerReply.Closed)
        assertThat(roundTrip(PdfWorkerReply.Failed(PdfWorkerFailure.NO_PAGES, "none")))
            .isEqualTo(PdfWorkerReply.Failed(PdfWorkerFailure.NO_PAGES, "none"))
    }

    @Test
    fun `an unknown reply kind is refused rather than guessed at`() {
        val message = PdfWire.replyMessage(1, PdfWorkerReply.Closed).message
        message.arg2 = 999

        assertFailsWith<IllegalArgumentException> { PdfWire.decodeReply(message) }
    }

    @Test
    fun `a page size request keeps its handle and page`() {
        val message = PdfWire.requestMessage(PdfWorkerRequest.PageSize(5, 9L, 2), replyTo, null)

        val decoded = PdfWire.decodeRequest(message)

        assertThat(decoded).isEqualTo(PdfWorkerRequest.PageSize(5, 9L, 2))
    }

    @Test
    fun `a render request keeps every field of its tile`() {
        val request = PdfWorkerRequest.Render(
            requestId = 8,
            handle = 3L,
            tile = TileRequest(page = 1, scale = 2.5f, left = 16, top = 32, width = 256, height = 128),
        )

        val decoded = PdfWire.decodeRequest(PdfWire.requestMessage(request, replyTo, null))

        assertThat(decoded).isEqualTo(request)
    }

    @Test
    fun `links, text, outline and close requests keep their handles`() {
        val requests = listOf(
            PdfWorkerRequest.Links(1, 2L, 3),
            PdfWorkerRequest.PageText(2, 2L, 4),
            PdfWorkerRequest.Outline(3, 2L),
            PdfWorkerRequest.PageLabel(4, 2L, 5),
            PdfWorkerRequest.Close(5, 2L),
        )

        for (request in requests) {
            assertThat(PdfWire.decodeRequest(PdfWire.requestMessage(request, replyTo, null))).isEqualTo(request)
        }
    }

    @Test
    fun `a cancel names the request it stops`() {
        val message = PdfWire.cancelMessage(requestId = 17)

        assertThat(message.what).isEqualTo(PdfWire.MSG_CANCEL)
        assertThat(message.arg1).isEqualTo(17)
    }

    @Test
    fun `an open request carries its password in the bundle, and an open without one carries none`() {
        val with = PdfWire.requestMessage(PdfWorkerRequest.Open(1, { error("unused") }, "pw"), replyTo, null)
        val without = PdfWire.requestMessage(PdfWorkerRequest.Open(2, { error("unused") }), replyTo, null)

        assertThat(with.data.getString("password")).isEqualTo("pw")
        assertThat(without.data.containsKey("password")).isFalse()
    }

    @Test
    fun `a wrong-password refusal keeps its reason across the wire`() {
        val reply = PdfWorkerReply.Failed(PdfWorkerFailure.WRONG_PASSWORD, "WRONG_PASSWORD")

        assertThat(roundTrip(reply)).isEqualTo(reply)
    }

    @Test
    fun `a request with an unknown operation is not decoded`() {
        val message = PdfWire.requestMessage(PdfWorkerRequest.Close(1, 1L), replyTo, null)
        message.arg2 = 0

        assertThat(PdfWire.decodeRequest(message)).isNull()
    }

    @Test
    fun `page text keeps its picture boxes and bold flags across the wire`() {
        val text = PdfPageText(
            codePoints = intArrayOf('H'.code, 'i'.code),
            boxes = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f),
            images = listOf(PdfRect(10f, 20f, 30f, 40f)),
            bold = booleanArrayOf(true, false),
        )

        val read = PdfWire.textFrom(PdfWire.textBytes(text), text.size)

        assertThat(read.codePoints.toList()).isEqualTo(text.codePoints.toList())
        assertThat(read.boxes.toList()).isEqualTo(text.boxes.toList())
        assertThat(read.images).containsExactly(PdfRect(10f, 20f, 30f, 40f))
        assertThat(read.bold.toList()).containsExactly(true, false).inOrder()
    }

    @Test
    fun `a page with only a picture keeps the picture`() {
        val text = PdfPageText(IntArray(0), FloatArray(0), images = listOf(PdfRect(0f, 0f, 100f, 50f)))

        val read = PdfWire.textFrom(PdfWire.textBytes(text), 0)

        assertThat(read.images).containsExactly(PdfRect(0f, 0f, 100f, 50f))
        assertThat(read.isBold(0)).isFalse()
    }

    @Test
    fun a_text_block_too_short_for_its_claimed_characters_is_refused_before_anything_is_allocated() {
        // A damaged count of a billion characters in a 20-byte block: refused with the reason, not an out-of-memory allocation.
        assertFailsWith<IllegalArgumentException> {
            PdfWire.textFrom(ByteArray(20), 1_000_000_000)
        }
    }
}
