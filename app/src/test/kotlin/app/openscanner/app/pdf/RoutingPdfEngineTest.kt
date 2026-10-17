// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.pdf

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.test.assertFailsWith

/**
 * The routing of the viewer's one engine (phase 4.5 with 3.2): a library document is read in process, an external document is read in
 * the isolated worker, and the password reaches whichever engine reads it. The two engines are recording fakes.
 */
class RoutingPdfEngineTest {
    /** Records every open it is asked for, and answers with a document of [pages] pages or with [refusal]. */
    private class RecordingEngine(
        private val pages: Int = 1,
        private val refusal: PdfOpenFailure? = null,
    ) : PdfEngine {
        val opened = mutableListOf<Pair<PdfSource, String?>>()

        override suspend fun open(source: PdfSource, password: String?): PdfDocument {
            opened += source to password
            refusal?.let { throw PdfOpenException(it) }
            return StubDocument(pages)
        }
    }

    private class StubDocument(override val pageCount: Int) : PdfDocument {
        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = null

        override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

        override suspend fun close() = Unit
    }

    private val library = RecordingEngine()
    private val external = RecordingEngine()
    private val routing = RoutingPdfEngine(library = library, external = external)

    @Test
    fun `a library document is read in process, and the external engine is not asked`() = runTest {
        val file = File("library-copy.pdf")

        val document = routing.open(PdfSource.FilePath(file))

        assertThat(document.pageCount).isEqualTo(1)
        assertThat(library.opened).containsExactly(PdfSource.FilePath(file) to null)
        assertThat(external.opened).isEmpty()
    }

    @Test
    fun `an external document, given as a descriptor, is read in the isolated worker`() = runTest {
        routing.open(PdfSource.Descriptor(fd = 42))

        assertThat(external.opened).containsExactly(PdfSource.Descriptor(fd = 42) to null)
        assertThat(library.opened).isEmpty()
    }

    @Test
    fun `a password reaches the engine that reads the document, unchanged`() = runTest {
        routing.open(PdfSource.Descriptor(fd = 7), password = "secret")
        routing.open(PdfSource.FilePath(File("locked.pdf")), password = "also-secret")

        assertThat(external.opened.single().second).isEqualTo("secret")
        assertThat(library.opened.single().second).isEqualTo("also-secret")
    }

    @Test
    fun `a refusal from the worker reaches the viewer with its reason, and the library engine is not tried`() = runTest {
        val worker = RecordingEngine(refusal = PdfOpenFailure.UNSAFE)
        val routed = RoutingPdfEngine(library = library, external = worker)

        val failure = assertFailsWith<PdfOpenException> { routed.open(PdfSource.Descriptor(fd = 3)) }

        assertThat(failure.reason).isEqualTo(PdfOpenFailure.UNSAFE)
        assertThat(library.opened).isEmpty()
    }

    @Test
    fun `a wrong or missing password from the worker is passed through as its own reason`() = runTest {
        val worker = RecordingEngine(refusal = PdfOpenFailure.WRONG_PASSWORD)
        val routed = RoutingPdfEngine(library = library, external = worker)

        val failure = assertFailsWith<PdfOpenException> { routed.open(PdfSource.Descriptor(fd = 3), password = "nope") }

        assertThat(failure.reason).isEqualTo(PdfOpenFailure.WRONG_PASSWORD)
        assertThat(worker.opened.single().second).isEqualTo("nope")
    }
}
