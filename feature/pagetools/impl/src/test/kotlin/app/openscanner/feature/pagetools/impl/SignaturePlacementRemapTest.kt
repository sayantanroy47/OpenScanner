// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignaturePlacementRemapTest {
    private fun placement(id: String, page: Int) = SignaturePlacementRecord(
        id = id,
        documentId = "doc",
        pageIndex = page,
        centreX = 10f,
        centreY = 20f,
        widthPt = 100f,
        heightPt = 40f,
        rotationDegrees = 0f,
        assetId = "asset",
        colourRgb = null,
        stampText = null,
    )

    /** A document of three pages, none turned: the file's turn is 0 for each. */
    private val untouched: (Int) -> Int = { 0 }

    @Test
    fun `a placement stays on its page when the order is kept`() {
        val pages = listOf(OutputPage(0, 0), OutputPage(1, 0), OutputPage(2, 0))
        val result = SignaturePlacementRemap.remap(listOf(placement("a", 1)), pages, untouched)

        assertThat(result.moved).isEmpty()
        assertThat(result.removedIds).isEmpty()
    }

    @Test
    fun `a placement follows its page when the page is moved`() {
        // Page 2 is moved to the front: the old page 0 is now at 1, and the old page 2 is now at 0.
        val pages = listOf(OutputPage(2, 0), OutputPage(0, 0), OutputPage(1, 0))
        val result = SignaturePlacementRemap.remap(listOf(placement("a", 2), placement("b", 0)), pages, untouched)

        assertThat(result.moved.map { it.id to it.pageIndex }).containsExactly("a" to 0, "b" to 1)
        assertThat(result.removedIds).isEmpty()
    }

    @Test
    fun `a placement on a removed page is dropped with it`() {
        val pages = listOf(OutputPage(0, 0), OutputPage(2, 0))
        val result = SignaturePlacementRemap.remap(listOf(placement("gone", 1), placement("kept", 2)), pages, untouched)

        assertThat(result.removedIds).containsExactly("gone")
        assertThat(result.moved.map { it.id to it.pageIndex }).containsExactly("kept" to 1)
        assertThat(result.turnedOff).isEqualTo(0)
    }

    @Test
    fun `a placement on a turned page is taken off and counted`() {
        val pages = listOf(OutputPage(0, 0), OutputPage(1, 90), OutputPage(2, 0))
        val result = SignaturePlacementRemap.remap(listOf(placement("turned", 1)), pages, untouched)

        assertThat(result.removedIds).containsExactly("turned")
        assertThat(result.turnedOff).isEqualTo(1)
        assertThat(result.moved).isEmpty()
    }

    @Test
    fun `a page that was already turned in its file is not turned by the save`() {
        val pages = listOf(OutputPage(0, 90), OutputPage(1, 0))
        val fileTurn: (Int) -> Int = { if (it == 0) 90 else 0 }
        val result = SignaturePlacementRemap.remap(listOf(placement("a", 0)), pages, fileTurn)

        assertThat(result.removedIds).isEmpty()
        assertThat(result.turnedOff).isEqualTo(0)
    }

    @Test
    fun `pages from another document do not take a placement of this one`() {
        // Page 1 of this document is still there; an inserted page of another document sits in front of it.
        val pages = listOf(OutputPage(0, 0, document = DocumentId("other")), OutputPage(1, 0))
        val result = SignaturePlacementRemap.remap(listOf(placement("a", 1)), pages, untouched)

        assertThat(result.moved).isEmpty()
        assertThat(result.removedIds).isEmpty()
    }
}
