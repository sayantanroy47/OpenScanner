// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentHistoryRoute
import com.google.common.truth.Truth.assertThat
import kotlin.time.Instant
import org.junit.Test

/** The version history as a document action (FR-LIB-012): offered for scans and PDFs, and opening the history of that document. */
class HistoryDocumentActionTest {
    private fun document(id: String, kind: DocumentKind) = Document(
        id = DocumentId(id),
        kind = kind,
        title = "Document $id",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `the action has its stable id, its place in the list and its label`() {
        assertThat(HistoryDocumentAction.id).isEqualTo("document.history")
        assertThat(HistoryDocumentAction.order).isEqualTo(80)
        assertThat(HistoryDocumentAction.labelRes).isEqualTo(R.string.os_feature_history_impl_action_history)
        assertThat(HistoryDocumentAction.icon).isEqualTo(OsIcons.Undo)
    }

    @Test
    fun `the action is offered for a scan document`() {
        assertThat(HistoryDocumentAction.isAvailable(document("scan", DocumentKind.SCAN))).isTrue()
    }

    @Test
    fun `the action is offered for a PDF document`() {
        assertThat(HistoryDocumentAction.isAvailable(document("pdf", DocumentKind.PDF))).isTrue()
    }

    @Test
    fun `the action opens the history of the document it is applied to`() {
        val route = HistoryDocumentAction.destination(document("doc-1", DocumentKind.PDF))

        assertThat(route).isEqualTo(DocumentHistoryRoute(documentId = "doc-1"))
    }
}
