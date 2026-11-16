// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

/** What an import learns about a file it cannot draw (A5-019): the reason, not just zero pages. */
class IsolatedDocumentRasterizerTest {
    private val file = File("unused-in-tests.pdf")

    private fun rasterizer(script: suspend (PdfWorkerRequest) -> PdfWorkerReply): IsolatedDocumentRasterizer =
        IsolatedDocumentRasterizer(IsolatedPdfEngine(FakeLinkFactory(script)), Dispatchers.Unconfined)

    @Test
    fun `a password-protected file reports that it needs a password, and still has no pages`() = runTest {
        val rasterizer = rasterizer { request ->
            if (request is PdfWorkerRequest.Open) PdfWorkerReply.Failed(PdfWorkerFailure.PASSWORD_REQUIRED) else PdfWorkerReply.Closed
        }

        assertThat(rasterizer.openFailure(file)).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
        assertThat(rasterizer.pageCount(file)).isEqualTo(0)
    }

    @Test
    fun `a damaged file reports that it cannot be read`() = runTest {
        val rasterizer = rasterizer { request ->
            if (request is PdfWorkerRequest.Open) PdfWorkerReply.Failed(PdfWorkerFailure.UNREADABLE) else PdfWorkerReply.Closed
        }

        assertThat(rasterizer.openFailure(file)).isEqualTo(PdfOpenFailure.UNREADABLE)
    }

    @Test
    fun `a readable file has no failure`() = runTest {
        val rasterizer = rasterizer { request ->
            if (request is PdfWorkerRequest.Open) PdfWorkerReply.Opened(handle = 3L, pageCount = 1) else PdfWorkerReply.Closed
        }

        assertThat(rasterizer.openFailure(file)).isNull()
    }

    @Test
    fun `a page whose worker is lost while it is drawn is null and does not throw`() = runTest {
        // The worker answers the open, then fails the page-size query: an import must see "no picture", not an exception.
        val rasterizer = rasterizer { request ->
            when (request) {
                is PdfWorkerRequest.Open -> PdfWorkerReply.Opened(handle = 3L, pageCount = 1)
                is PdfWorkerRequest.PageSizes -> PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR)
                else -> PdfWorkerReply.Closed
            }
        }

        assertThat(rasterizer.render(file, 0, 300, 2480)).isNull()
        assertThat(rasterizer.renderRgb(file, 0, 300, 2480)).isNull()
    }

    @Test
    fun `a page too large to hold as a picture is refused before any tile is drawn`() = runTest {
        // A 20000 x 20000 pt page at 300 dpi is about 83000 pixels a side: its ARGB picture would be far past the cap, so the app must not
        // allocate it (a hostile MediaBox would otherwise exhaust the app's own heap).
        var tilesRequested = 0
        val rasterizer = rasterizer { request ->
            when (request) {
                is PdfWorkerRequest.Open -> {
                    PdfWorkerReply.Opened(handle = 3L, pageCount = 1)
                }

                is PdfWorkerRequest.PageSizes -> {
                    PdfWorkerReply.Sizes(listOf(PdfSize(20_000f, 20_000f)))
                }

                is PdfWorkerRequest.Render -> {
                    tilesRequested++
                    PdfWorkerReply.Failed(PdfWorkerFailure.PARSER_ERROR)
                }

                else -> {
                    PdfWorkerReply.Closed
                }
            }
        }

        assertThat(rasterizer.render(file, 0, dpi = 300, maxLongEdgePx = 0)).isNull()
        assertThat(tilesRequested).isEqualTo(0)
    }

    @Test
    fun `renderRgb joins the worker tiles into rgb, and a zero edge cap draws the page at its size`() = runTest {
        // A 2 x 2 point page at 72 dpi is 2 x 2 pixels, drawn as one RGBA tile; the alpha byte is dropped.
        val rasterizer = rasterizer { request ->
            when (request) {
                is PdfWorkerRequest.Open -> PdfWorkerReply.Opened(handle = 3L, pageCount = 1)

                is PdfWorkerRequest.PageSizes -> PdfWorkerReply.Sizes(listOf(PdfSize(2f, 2f)))

                is PdfWorkerRequest.Render -> PdfWorkerReply.Tile(
                    RenderedTile(
                        width = 2,
                        height = 2,
                        rgba = byteArrayOf(
                            10, 20, 30, -1,
                            40, 50, 60, -1,
                            70, 80, 90, -1,
                            100, 110, 120, -1,
                        ),
                    ),
                )

                else -> PdfWorkerReply.Closed
            }
        }

        val page = rasterizer.renderRgb(file, 0, dpi = 72, maxLongEdgePx = 0)

        assertThat(page).isNotNull()
        assertThat(page!!.width).isEqualTo(2)
        assertThat(page.height).isEqualTo(2)
        assertThat(page.rgb.map { it.toInt() }).containsExactly(
            10, 20, 30, 40, 50, 60,
            70, 80, 90, 100, 110, 120,
        ).inOrder()
    }
}
