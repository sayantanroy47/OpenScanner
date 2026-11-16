// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

class PageRuleReaderTest {
    /** A document whose every page renders as white, with the rule of [rows] drawn across it, and which counts its renders. */
    private class FakeDocument(
        private val ruleRows: IntRange? = null,
        private val failure: Throwable? = null,
        private val nothing: Boolean = false,
    ) : PdfDocument {
        var renders = 0
        var closed = false
        val requests = mutableListOf<TileRequest>()

        override val pageCount: Int = 1

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(200f, 300f)

        override suspend fun pageLabel(index: Int): String = "1"

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? {
            renders++
            requests += request
            failure?.let { throw it }
            if (nothing) return null
            val width = request.width
            val height = request.height
            val rgba = ByteArray(width * height * 4) { 255.toByte() }
            ruleRows?.let { rows ->
                for (y in rows) {
                    for (x in 30 until 270) {
                        val at = (y * width + x) * 4
                        rgba[at] = 20
                        rgba[at + 1] = 20
                        rgba[at + 2] = 20
                    }
                }
            }
            return RenderedTile(width, height, rgba)
        }

        override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

        override suspend fun close() {
            closed = true
        }
    }

    private class FakeEngine(private val document: PdfDocument) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = document
    }

    @Test
    fun a_rule_is_found_in_points_and_its_bottom_edge_is_the_rule_bottom() = runTest {
        val document = FakeDocument(ruleRows = 300..301)
        val reader = PageRuleReader.open(FakeEngine(document), File("doc.pdf"))
        val lines = reader.lines(page = 0, pageWidthPt = 200f, pageHeightPt = 300f)
        assertThat(lines).hasSize(1)
        // The render is 1.5 pixels a point: columns 30 to 270 are 20 to 180 points, and the rule's bottom edge is below row 301.
        assertThat(lines[0].leftPt).isWithin(0.01f).of(20f)
        assertThat(lines[0].rightPt).isWithin(0.01f).of(180f)
        assertThat(lines[0].yPt).isWithin(0.01f).of(302f / 1.5f)
    }

    @Test
    fun a_page_with_no_rule_has_no_lines() = runTest {
        val reader = PageRuleReader.open(FakeEngine(FakeDocument()), File("doc.pdf"))
        assertThat(reader.lines(0, 200f, 300f)).isEmpty()
    }

    @Test
    fun the_lines_of_a_page_are_found_once_and_kept() = runTest {
        val document = FakeDocument(ruleRows = 300..301)
        val reader = PageRuleReader.open(FakeEngine(document), File("doc.pdf"))
        val first = reader.lines(0, 200f, 300f)
        val second = reader.lines(0, 200f, 300f)
        assertThat(second).isEqualTo(first)
        assertThat(document.renders).isEqualTo(1)
    }

    @Test
    fun a_page_that_cannot_be_rendered_has_no_lines_and_does_not_throw() = runTest {
        val reader = PageRuleReader.open(FakeEngine(FakeDocument(failure = IllegalStateException("bad page"))), File("d.pdf"))
        assertThat(reader.lines(0, 200f, 300f)).isEmpty()
    }

    @Test
    fun a_render_that_returns_nothing_has_no_lines() = runTest {
        val reader = PageRuleReader.open(FakeEngine(FakeDocument(nothing = true)), File("d.pdf"))
        assertThat(reader.lines(0, 200f, 300f)).isEmpty()
    }

    @Test
    fun cancellation_is_passed_on_and_not_swallowed() = runTest {
        val reader = PageRuleReader.open(FakeEngine(FakeDocument(failure = CancellationException("stop"))), File("d.pdf"))
        val thrown = runCatching { reader.lines(0, 200f, 300f) }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun a_degenerate_page_has_no_lines_and_no_render() = runTest {
        val document = FakeDocument(ruleRows = 1..2)
        val reader = PageRuleReader.open(FakeEngine(document), File("d.pdf"))
        assertThat(reader.lines(0, 0f, 300f)).isEmpty()
        assertThat(document.renders).isEqualTo(0)
    }

    @Test
    fun a_very_large_page_is_rendered_no_larger_than_the_limit() = runTest {
        val document = FakeDocument()
        val reader = PageRuleReader.open(FakeEngine(document), File("d.pdf"))
        reader.lines(0, 5000f, 9000f)
        val request = document.requests.single()
        assertThat(request.width).isAtMost(PageRuleReader.MAX_RENDER_PX)
        assertThat(request.height).isAtMost(PageRuleReader.MAX_RENDER_PX)
    }

    @Test
    fun closing_releases_the_document() = runTest {
        val document = FakeDocument()
        val reader = PageRuleReader.open(FakeEngine(document), File("d.pdf"))
        reader.close()
        assertThat(document.closed).isTrue()
    }

    @Test
    fun a_closed_reader_finds_no_rules_and_renders_nothing() = runTest {
        // The ViewModel lets go of the reader after Finalize replaced the file; a snap still in flight must not render on it.
        val document = FakeDocument(ruleRows = 300..301)
        val reader = PageRuleReader.open(FakeEngine(document), File("d.pdf"))
        reader.close()
        assertThat(reader.lines(0, 200f, 300f)).isEmpty()
        assertThat(document.renders).isEqualTo(0)
    }

    @Test
    fun closing_twice_closes_the_document_once() = runTest {
        var closes = 0
        val document = object : PdfDocument by FakeDocument() {
            override suspend fun close() {
                closes++
            }
        }
        val reader = PageRuleReader.open(FakeEngine(document), File("d.pdf"))
        reader.close()
        reader.close()
        assertThat(closes).isEqualTo(1)
    }
}
