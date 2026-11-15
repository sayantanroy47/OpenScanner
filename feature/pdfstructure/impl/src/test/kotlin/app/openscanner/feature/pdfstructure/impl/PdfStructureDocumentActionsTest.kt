// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.PdfStructureRoute
import app.openscanner.core.navigation.destinationFor
import com.google.common.truth.Truth.assertThat
import kotlin.time.Instant
import org.junit.Test

/** The PDF structure "Do more" actions: a scan has no PDF file, so it must reach the copy step first, never the structure screen. */
class PdfStructureDocumentActionsTest {
    private fun doc(kind: DocumentKind) = Document(
        id = DocumentId("d"),
        kind = kind,
        title = "Sample",
        processingState = ProcessingState.IDLE,
        firstLine = null,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a scan goes through the PDF copy step before bookmarks, page labels or make searchable`() {
        val scan = doc(DocumentKind.SCAN)

        assertThat(OutlineDocumentAction.destinationFor(scan)).isEqualTo(PdfCopyRoute(documentId = "d", actionId = "pdf.outline"))
        assertThat(PageLabelsDocumentAction.destinationFor(scan)).isEqualTo(PdfCopyRoute(documentId = "d", actionId = "pdf.page-labels"))
        assertThat(MakeSearchableDocumentAction.destinationFor(scan)).isEqualTo(PdfCopyRoute(documentId = "d", actionId = "pdf.searchable"))
    }

    @Test
    fun `an imported PDF opens its structure screen directly`() {
        val pdf = doc(DocumentKind.PDF)

        assertThat(OutlineDocumentAction.destinationFor(pdf))
            .isEqualTo(PdfStructureRoute(documentId = "d", section = PdfStructureSection.BOOKMARKS.name))
        assertThat(PageLabelsDocumentAction.destinationFor(pdf))
            .isEqualTo(PdfStructureRoute(documentId = "d", section = PdfStructureSection.LABELS.name))
        assertThat(MakeSearchableDocumentAction.destinationFor(pdf))
            .isEqualTo(PdfStructureRoute(documentId = "d", section = PdfStructureSection.SEARCHABLE.name))
    }
}
