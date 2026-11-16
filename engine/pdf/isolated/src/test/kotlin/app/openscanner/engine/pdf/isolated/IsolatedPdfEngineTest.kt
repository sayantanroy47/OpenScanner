// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.test.assertFailsWith

/**
 * The app-side engine (phase 4.5): what a caller of [app.openscanner.engine.pdf.viewer.PdfEngine] sees when the worker answers, refuses,
 * dies, or stops answering. The worker is a scripted fake.
 */
class IsolatedPdfEngineTest {
    private val file = File("unused-in-tests.pdf")

    /** The source the tests open: a path the fake transport never reads, since the descriptor is only made by the real link. */
    private val source = PdfSource.FilePath(file)

    /** A healthy worker, unless [overrides] answers a request first (it may also throw, to simulate a death). */
    private fun worker(
        overrides: suspend (PdfWorkerRequest) -> PdfWorkerReply? = { null },
    ): suspend (PdfWorkerRequest) -> PdfWorkerReply =
        { request ->
            overrides(request) ?: when (request) {
                is PdfWorkerRequest.Open -> PdfWorkerReply.Opened(handle = 7L, pageCount = 2)
                is PdfWorkerRequest.PageSize -> PdfWorkerReply.Size(612f, 792f)
                is PdfWorkerRequest.PageSizes -> PdfWorkerReply.Sizes(List(request.count) { PdfSize(612f, 792f) })
                is PdfWorkerRequest.PageLabel -> PdfWorkerReply.Label("iv")
                is PdfWorkerRequest.Outline -> PdfWorkerReply.OutlineItems(emptyList())
                is PdfWorkerRequest.Links -> PdfWorkerReply.LinkList(emptyList())
                is PdfWorkerRequest.PageText -> PdfWorkerReply.Text(PdfPageText.EMPTY)
                is PdfWorkerRequest.Render -> PdfWorkerReply.Tile(null)
                is PdfWorkerRequest.Close -> PdfWorkerReply.Closed
            }
        }

    private fun tile(page: Int = 0) = TileRequest(page = page, scale = 1f, left = 0, top = 0, width = 2, height = 2)

    private fun engine(factory: FakeLinkFactory, timeouts: PdfWorkerTimeouts = PdfWorkerTimeouts()) =
        IsolatedPdfEngine(factory, timeouts)

    @Test
    fun `a read that fails at the worker boundary is reported as an unreadable file (A7b-021)`() = runTest {
        val factory = PdfWorkerLinkFactory { _ -> throw IOException("the worker's channel refused the file") }

        val refused = assertFailsWith<PdfOpenException> { IsolatedPdfEngine(factory).open(source) }

        assertThat(refused.reason).isEqualTo(PdfOpenFailure.UNREADABLE)
    }

    @Test
    fun `an opened document reports the page count the worker sent`() = runTest {
        val factory = FakeLinkFactory(worker())

        val document = engine(factory).open(source)

        assertThat(document.pageCount).isEqualTo(2)
    }

    @Test
    fun `a page size is asked of the worker once and then remembered`() = runTest {
        val factory = FakeLinkFactory(worker())
        val document = engine(factory).open(source)

        val first = document.pageSize(0)
        val second = document.pageSize(0)

        assertThat(first).isEqualTo(second)
        assertThat(factory.links.single().sent.count { it is PdfWorkerRequest.PageSizes }).isEqualTo(1)
    }

    @Test
    fun `the sizes of a whole window of pages come back in one call (A7-021)`() = runTest {
        val factory = FakeLinkFactory(worker())
        val document = engine(factory).open(source)

        // The document has two pages: the first size asks for both, so the second is answered from the window, not the worker.
        document.pageSize(0)
        val second = document.pageSize(1)

        assertThat(second).isEqualTo(PdfSize(612f, 792f))
        val asked = factory.links.single().sent.filterIsInstance<PdfWorkerRequest.PageSizes>()
        assertThat(asked).containsExactly(PdfWorkerRequest.PageSizes(asked.single().requestId, 7L, 0, 2))
    }

    @Test
    fun `a blank page label falls back to the page number`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.PageLabel) PdfWorkerReply.Label("") else null
            },
        )
        val document = engine(factory).open(source)

        assertThat(document.pageLabel(0)).isEqualTo("1")
    }

    @Test
    fun `outline, links and text come back exactly as the worker sent them`() = runTest {
        val outline = listOf(PdfOutlineItem("Intro", 0, PdfLinkTarget.Page(1)), PdfOutlineItem("Appendix", 1, null))
        val links = listOf(PdfLink(PdfRect(1f, 2f, 3f, 4f), PdfLinkTarget.External("https://example.test")))
        val text = PdfPageText(intArrayOf('H'.code, PdfPageText.NEWLINE), floatArrayOf(0f, 0f, 5f, 5f, 0f, 0f, 0f, 0f))
        val factory = FakeLinkFactory(
            worker { request ->
                when (request) {
                    is PdfWorkerRequest.Outline -> PdfWorkerReply.OutlineItems(outline)
                    is PdfWorkerRequest.Links -> PdfWorkerReply.LinkList(links)
                    is PdfWorkerRequest.PageText -> PdfWorkerReply.Text(text)
                    else -> null
                }
            },
        )
        val document = engine(factory).open(source)

        assertThat(document.outline()).isEqualTo(outline)
        assertThat(document.links(0)).isEqualTo(links)
        assertThat(document.pageText(0).codePoints.toList()).containsExactly('H'.code, PdfPageText.NEWLINE).inOrder()
    }

    @Test
    fun `a rendered tile is the one the worker drew`() = runTest {
        val drawn = RenderedTile(2, 2, ByteArray(16) { it.toByte() })
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Render) PdfWorkerReply.Tile(drawn) else null
            },
        )
        val document = engine(factory).open(source)

        val tile = document.renderTile(tile())

        assertThat(tile).isSameInstanceAs(drawn)
    }

    @Test
    fun `a page the worker cannot draw is a null tile, as in the in-process engine`() = runTest {
        val document = engine(FakeLinkFactory(worker())).open(source)

        assertThat(document.renderTile(tile())).isNull()
    }

    @Test
    fun `each worker refusal maps to the matching open failure`() = runTest {
        val mapping = mapOf(
            PdfWorkerFailure.PASSWORD_REQUIRED to PdfOpenFailure.PASSWORD_REQUIRED,
            PdfWorkerFailure.WRONG_PASSWORD to PdfOpenFailure.WRONG_PASSWORD,
            PdfWorkerFailure.UNREADABLE to PdfOpenFailure.UNREADABLE,
            PdfWorkerFailure.NO_PAGES to PdfOpenFailure.NO_PAGES,
            PdfWorkerFailure.TOO_MANY_DOCUMENTS to PdfOpenFailure.UNREADABLE,
            PdfWorkerFailure.PARSER_ERROR to PdfOpenFailure.UNSAFE,
            PdfWorkerFailure.UNKNOWN_DOCUMENT to PdfOpenFailure.UNSAFE,
            PdfWorkerFailure.CANCELLED to PdfOpenFailure.UNSAFE,
            PdfWorkerFailure.BAD_REQUEST to PdfOpenFailure.UNSAFE,
            PdfWorkerFailure.REPLY_TOO_LARGE to PdfOpenFailure.UNSAFE,
        )
        for ((workerFailure, expected) in mapping) {
            val factory = FakeLinkFactory(
                worker { request ->
                    if (request is PdfWorkerRequest.Open) PdfWorkerReply.Failed(workerFailure) else null
                },
            )
            val refused = assertFailsWith<PdfOpenException> { engine(factory).open(source) }
            assertThat(refused.reason).isEqualTo(expected)
        }
    }

    @Test
    fun `a worker that dies while opening makes the file unsafe, and the app keeps running`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Open) throw app.openscanner.engine.pdf.isolated.PdfWorkerDiedException() else null
            },
        )

        val refused = assertFailsWith<PdfOpenException> { engine(factory).open(source) }

        assertThat(refused.reason).isEqualTo(PdfOpenFailure.UNSAFE)
    }

    @Test
    fun `a worker that never answers an open is stopped and the file is unsafe`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Open) wedged(request) else null
            },
        )

        val refused = assertFailsWith<PdfOpenException> {
            engine(factory, PdfWorkerTimeouts(open = 1_000L)).open(source)
        }

        assertThat(refused.reason).isEqualTo(PdfOpenFailure.UNSAFE)
        assertThat(factory.links.single().killed).isTrue()
    }

    @Test
    fun `an open answered with something other than a document is unsafe`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Open) PdfWorkerReply.Closed else null
            },
        )

        val refused = assertFailsWith<PdfOpenException> { engine(factory).open(source) }

        assertThat(refused.reason).isEqualTo(PdfOpenFailure.UNSAFE)
    }

    @Test
    fun `a parser failure on a query makes the document unsafe`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.PageSizes) PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR) else null
            },
        )
        val document = engine(factory).open(source)

        val failure = assertFailsWith<PdfOpenException> { document.pageSize(0) }

        assertThat(failure.reason).isEqualTo(PdfOpenFailure.UNSAFE)
    }

    @Test
    fun `a bad request on a query is an illegal argument, as in the in-process engine`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Links) PdfWorkerReply.Failed(PdfWorkerFailure.BAD_REQUEST, "bad") else null
            },
        )
        val document = engine(factory).open(source)

        assertFailsWith<IllegalArgumentException> { document.links(0) }
    }

    @Test
    fun `a page outside the document is refused before any request is sent`() = runTest {
        val factory = FakeLinkFactory(worker())
        val document = engine(factory).open(source)

        assertFailsWith<IllegalArgumentException> { document.pageSize(5) }
        assertThat(factory.links.single().sent.count { it is PdfWorkerRequest.PageSizes }).isEqualTo(0)
    }

    @Test
    fun `a render the worker stopped on a cancel is a cancellation for the caller`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Render) PdfWorkerReply.Failed(PdfWorkerFailure.CANCELLED) else null
            },
        )
        val document = engine(factory).open(source)

        assertFailsWith<CancellationException> { document.renderTile(tile()) }
    }

    @Test
    fun `a render that stops answering is stopped, returns null, and later queries report unsafe`() = runTest {
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Render) wedged(request) else null
            },
        )
        val document = engine(factory, PdfWorkerTimeouts(render = 500L)).open(source)

        assertThat(document.renderTile(tile())).isNull()
        assertThat(factory.links.single().killed).isTrue()

        val failure = assertFailsWith<PdfOpenException> { document.pageSize(0) }
        assertThat(failure.reason).isEqualTo(PdfOpenFailure.UNSAFE)
    }

    @Test
    fun `a render after the worker died is null, and nothing is sent to a new worker for it`() = runTest {
        val factory = FakeLinkFactory(worker())
        val proxy = engine(factory)
        val document = proxy.open(source)
        factory.links.single().simulateDeath()

        assertThat(document.renderTile(tile())).isNull()
        assertThat(factory.links.size).isEqualTo(1)
    }

    @Test
    fun `a document from a worker that was restarted reports itself unsafe rather than reading another document`() = runTest {
        val factory = FakeLinkFactory(worker())
        val proxy = engine(factory)
        val before = proxy.open(source)
        factory.links.single().simulateDeath()
        val after = proxy.open(source)

        assertFailsWith<PdfOpenException> { before.pageSize(0) }
        assertThat(after.pageSize(0)).isEqualTo(PdfSize(612f, 792f))
        assertThat(factory.links.last().sent.filterIsInstance<PdfWorkerRequest.PageSizes>()).hasSize(1)
    }

    @Test
    fun `a closed document refuses work as the in-process engine does`() = runTest {
        val factory = FakeLinkFactory(worker())
        val document = engine(factory).open(source)

        document.close()

        assertFailsWith<CancellationException> { document.pageSize(0) }
        assertThat(factory.links.single().sent.filterIsInstance<PdfWorkerRequest.Close>()).hasSize(1)
    }

    @Test
    fun `closing a document whose worker is gone does not throw`() = runTest {
        val factory = FakeLinkFactory(worker())
        val document = engine(factory).open(source)
        factory.links.single().simulateDeath()

        document.close()
    }

    @Test
    fun `a document closed by a cancelled caller is still closed on the worker`() = runTest {
        var closeAnswered = false
        val factory = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Close) {
                    // A transport that stops for a cancelled caller, as the Android link does.
                    currentCoroutineContext().ensureActive()
                    closeAnswered = true
                    PdfWorkerReply.Closed
                } else {
                    null
                }
            },
        )
        val document = engine(factory).open(source)

        launch(start = CoroutineStart.UNDISPATCHED) {
            cancel()
            document.close()
        }.join()

        assertThat(closeAnswered).isTrue()
    }

    @Test
    fun `a password is sent in the open request, and only there`() = runTest {
        val factory = FakeLinkFactory(worker())
        val proxy = engine(factory)

        proxy.open(source, password = "correct horse")

        val open = factory.links.single().sent.single() as PdfWorkerRequest.Open
        assertThat(open.password).isEqualTo("correct horse")
        assertThat(factory.links.single().sent.filterIsInstance<PdfWorkerRequest.PageSize>()).isEmpty()
    }

    @Test
    fun `no password is sent when none is given`() = runTest {
        val factory = FakeLinkFactory(worker())

        engine(factory).open(source)

        assertThat((factory.links.single().sent.single() as PdfWorkerRequest.Open).password).isNull()
    }

    @Test
    fun `a password the worker refuses is WRONG_PASSWORD, and a missing one is PASSWORD_REQUIRED`() = runTest {
        val wrong = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Open) PdfWorkerReply.Failed(PdfWorkerFailure.WRONG_PASSWORD) else null
            },
        )
        val missing = FakeLinkFactory(
            worker { request ->
                if (request is PdfWorkerRequest.Open) PdfWorkerReply.Failed(PdfWorkerFailure.PASSWORD_REQUIRED) else null
            },
        )

        val refusedWrong = assertFailsWith<PdfOpenException> { engine(wrong).open(source, password = "nope") }
        val refusedMissing = assertFailsWith<PdfOpenException> { engine(missing).open(source) }

        assertThat(refusedWrong.reason).isEqualTo(PdfOpenFailure.WRONG_PASSWORD)
        assertThat(refusedMissing.reason).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
    }

    @Test
    fun `a document opened with a password answers queries like any other`() = runTest {
        val factory = FakeLinkFactory(worker())

        val document = engine(factory).open(source, password = "secret")

        assertThat(document.pageCount).isEqualTo(2)
        assertThat(document.pageSize(0)).isEqualTo(PdfSize(612f, 792f))
    }

    @Test
    fun `shutdown releases the worker, and the next open starts a new one`() = runTest {
        val factory = FakeLinkFactory(worker())
        val engine = engine(factory)
        engine.open(source)

        engine.shutdown()
        engine.open(source)

        assertThat(factory.links[0].closed).isTrue()
        assertThat(factory.links).hasSize(2)
    }
}
