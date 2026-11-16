// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import app.openscanner.core.navigation.WarrantyRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** R.6 gap, R.14c: "Keep for a warranty" is offered on a receipt, and opens a new warranty with that document as its receipt. */
class KeepForWarrantyDocumentActionTest {
    private fun document(id: String, sourceMode: SourceMode, docType: DocumentType) = Document(
        id = DocumentId(id),
        title = "Receipt $id",
        docType = docType,
        sourceMode = sourceMode,
        createdAt = Instant.fromEpochMilliseconds(1L),
        updatedAt = Instant.fromEpochMilliseconds(1L),
    )

    @Test
    fun it_is_offered_on_a_receipt_and_not_on_an_ordinary_document() {
        val receipt = document("r1", SourceMode.RECEIPT, DocumentType.RECEIPT)
        val letter = document("d1", SourceMode.DOCUMENT, DocumentType.UNKNOWN)

        assertThat(KeepForWarrantyDocumentAction.isAvailable(receipt)).isTrue()
        assertThat(KeepForWarrantyDocumentAction.isAvailable(letter)).isFalse()
    }

    @Test
    fun it_opens_a_new_warranty_with_the_document_as_its_receipt() {
        val receipt = document("r1", SourceMode.RECEIPT, DocumentType.RECEIPT)

        assertThat(KeepForWarrantyDocumentAction.destination(receipt)).isEqualTo(WarrantyRoute(documentId = "r1"))
    }
}
