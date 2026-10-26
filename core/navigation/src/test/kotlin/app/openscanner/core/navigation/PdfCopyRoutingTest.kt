// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.ImageVector.Builder
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import com.google.common.truth.Truth.assertThat
import kotlin.time.Instant
import org.junit.Test

/** A PDF tool offered on a scan goes through the PDF copy step first (critique 2026-10-26, P0). */
class PdfCopyRoutingTest {
    private data class Opened(val id: String) : NavKey

    private class Action(override val id: String, override val needsPdf: Boolean) : DocumentAction {
        override val labelRes: Int = 1
        override val icon: ImageVector = Builder(defaultWidth = 1.dp, defaultHeight = 1.dp, viewportWidth = 1f, viewportHeight = 1f).build()
        override fun isAvailable(document: Document): Boolean = true
        override fun destination(document: Document): NavKey = Opened(document.id.value)
    }

    private fun doc(kind: DocumentKind) = Document(
        id = DocumentId("d"),
        kind = kind,
        title = "Letter",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a PDF action on a scan opens the PDF copy step`() {
        val action = Action("pdf.fill-sign", needsPdf = true)

        assertThat(action.destinationFor(doc(DocumentKind.SCAN))).isEqualTo(PdfCopyRoute(documentId = "d", actionId = "pdf.fill-sign"))
    }

    @Test
    fun `a PDF action on a PDF opens on it`() {
        val action = Action("pdf.fill-sign", needsPdf = true)

        assertThat(action.destinationFor(doc(DocumentKind.PDF))).isEqualTo(Opened("d"))
    }

    @Test
    fun `an action that works on scans is never sent to the copy step`() {
        val action = Action("document.verify", needsPdf = false)

        assertThat(action.destinationFor(doc(DocumentKind.SCAN))).isEqualTo(Opened("d"))
    }

    @Test
    fun `the Do more offer for a scan routes its PDF actions through the copy step`() {
        val offer = rankedOfferFor(doc(DocumentKind.SCAN), setOf(Action("pdf.fill-sign", needsPdf = true)))

        assertThat((offer.top + offer.rest).single().destination).isEqualTo(PdfCopyRoute(documentId = "d", actionId = "pdf.fill-sign"))
    }
}
