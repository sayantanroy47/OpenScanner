// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId

/**
 * A document's organising state (folder, colour label, pin) as it was before a bulk action (FR-LIB-004).
 *
 * `DocumentRepository.labelsOf` reads it, and `restoreLabels` writes it back, so an undo puts each field exactly where it was.
 */
data class DocumentLabels(
    val id: DocumentId,
    val folder: FolderId?,
    val color: DocumentColor?,
    val pinned: Boolean,
)
