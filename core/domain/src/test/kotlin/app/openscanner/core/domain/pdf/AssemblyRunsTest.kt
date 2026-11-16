// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AssemblyRunsTest {
    private val other = DocumentId("other")
    private val inserted = mapOf(
        other to
            InsertedFile(
                path = "/library/other.pdf",
                password = null,
                info = PdfInfo(0, emptyList(), emptyList(), false, PdfPermissions.ALL),
            ),
    )

    private fun own(index: Int, rotation: Int = 0) = OutputPage(index, rotation)

    @Test
    fun `consecutive pages from one file form one run, in their order`() {
        val runs = AssemblyRuns.runs(listOf(own(2), own(0), own(1)), "/doc.pdf", "pw", emptyMap())

        assertThat(runs).containsExactly(
            PdfSource("/doc.pdf", "pw", listOf(PdfSourcePage(2, 0), PdfSourcePage(0, 0), PdfSourcePage(1, 0))),
        )
    }

    @Test
    fun `an order that alternates between files is cut into runs, so the writer keeps it`() {
        val pages = listOf(own(0), OutputPage(0, 0, document = other), own(1))

        val runs = AssemblyRuns.runs(pages, "/doc.pdf", null, inserted)

        assertThat(runs.map { it.path }).containsExactly("/doc.pdf", "/library/other.pdf", "/doc.pdf").inOrder()
        assertThat(runs.map { it.pages.map { page -> page.index } })
            .containsExactly(listOf(0), listOf(0), listOf(1)).inOrder()
    }

    @Test
    fun `an inserted document is read with no password, as it was inserted`() {
        val runs = AssemblyRuns.runs(listOf(OutputPage(0, 0, document = other)), "/doc.pdf", "own-pw", inserted)

        assertThat(runs.single().password).isNull()
    }

    @Test
    fun `a blank page is its own run under the edited document's file`() {
        val pages = listOf(own(0), OutputPage(BLANK_PAGE_INDEX, 0), OutputPage(BLANK_PAGE_INDEX, 0), own(1))

        val runs = AssemblyRuns.runs(pages, "/doc.pdf", "pw", emptyMap())

        assertThat(runs.map { it.path }).containsExactly("/doc.pdf", "/doc.pdf", "/doc.pdf").inOrder()
        assertThat(runs[1].pages.map { it.index }).containsExactly(BLANK_PAGE_INDEX, BLANK_PAGE_INDEX).inOrder()
        assertThat(runs[1].password).isEqualTo("pw")
    }

    @Test
    fun `a duplicated page is written as a second copy in its place`() {
        val runs = AssemblyRuns.runs(listOf(own(3), own(3, rotation = 90)), "/doc.pdf", null, emptyMap())

        assertThat(runs.single().pages).containsExactly(PdfSourcePage(3, 0), PdfSourcePage(3, 90)).inOrder()
    }

    @Test
    fun `an empty list writes no runs`() {
        assertThat(AssemblyRuns.runs(emptyList(), "/doc.pdf", null, emptyMap())).isEmpty()
    }
}
