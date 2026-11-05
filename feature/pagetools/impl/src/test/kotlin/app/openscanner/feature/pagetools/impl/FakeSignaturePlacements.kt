// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId

/** Placements kept in memory, so an organizer test can see where each one went when the pages were saved (X7-006). */
class FakeSignaturePlacements(var stored: List<SignaturePlacementRecord> = emptyList()) : SignaturePlacements {
    override suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord> =
        stored.filter { it.documentId == documentId.value }

    override suspend fun move(record: SignaturePlacementRecord) {
        stored = stored.map { if (it.id == record.id) record else it }
    }

    override suspend fun remove(id: String) {
        stored = stored.filterNot { it.id == id }
    }
}
