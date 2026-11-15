// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import app.openscanner.engine.pdf.viewer.RenderedTile
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.test.assertFailsWith

/** The pure parts of the worker contract (phase 4.5): the process name, the watchdog limits and the tile-to-pixel conversion. */
class PdfWorkerProtocolTest {
    @Test
    fun `the worker process is recognised by the suffix the manifest gives it`() {
        assertThat(PdfParseProcess.isWorkerProcess("app.openscanner:pdfparse")).isTrue()
        // How API 36 names the isolated service process: the service class follows the process name.
        assertThat(PdfParseProcess.isWorkerProcess("app.openscanner.debug:pdfparse:app.openscanner.app.pdf.PdfParseService")).isTrue()
        assertThat(PdfParseProcess.isWorkerProcess("app.openscanner:pdfparser")).isFalse()
    }

    @Test
    fun `the app's own process, and a missing name, are not the worker`() {
        assertThat(PdfParseProcess.isWorkerProcess("app.openscanner")).isFalse()
        assertThat(PdfParseProcess.isWorkerProcess("app.openscanner:other")).isFalse()
        assertThat(PdfParseProcess.isWorkerProcess(null)).isFalse()
    }

    @Test
    fun `the default watchdogs give an open more time than a query or a render`() {
        val defaults = PdfWorkerTimeouts()

        assertThat(defaults.open).isGreaterThan(defaults.render)
        assertThat(defaults.render).isGreaterThan(defaults.query)
    }

    @Test
    fun `a watchdog with no positive limit is refused`() {
        assertFailsWith<IllegalArgumentException> { PdfWorkerTimeouts(query = 0L) }
        assertFailsWith<IllegalArgumentException> { PdfWorkerTimeouts(render = -1L) }
    }

    @Test
    fun `tile bytes become opaque ARGB pixels, row by row`() {
        val rgba = byteArrayOf(
            1, 2, 3, 0x7F,
            4, 5, 6, 0x7F,
        )

        val argb = IsolatedDocumentRasterizer.argbOf(RenderedTile(2, 1, rgba))

        assertThat(argb).asList().containsExactly(0xFF010203.toInt(), 0xFF040506.toInt()).inOrder()
    }

    @Test
    fun `an empty tile converts to no pixels`() {
        assertThat(IsolatedDocumentRasterizer.argbOf(RenderedTile(0, 0, ByteArray(0)))).isEmpty()
    }

    @Test
    fun `an open request names whether a password was given, and never prints it`() {
        val request = PdfWorkerRequest.Open(requestId = 7, descriptor = { error("not called") }, password = "hunter2")
        assertThat(request.toString()).doesNotContain("hunter2")
        assertThat(request.toString()).contains("passwordGiven=true")
        assertThat(PdfWorkerRequest.Open(requestId = 8, descriptor = { error("not called") }).toString()).contains("passwordGiven=false")
    }
}
