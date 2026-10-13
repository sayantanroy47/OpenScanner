// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.core.common.OsResult
import app.openscanner.core.model.DocumentId

/**
 * Cuts a saved document into several at the separator sheets in it (M1 1.16-04): the same reading and the same split the camera
 * makes when a session is finished, done afterwards from the document screen. An interface here because reading a page needs the
 * barcode reader and the picture decoder, which live with the camera.
 */
fun interface SeparatorSplitter {
    /**
     * The documents [documentId] became, in order; an empty list when it has no separator sheet (and nothing was changed). The
     * separator pages are removed and each part is named by [titleTemplate] (the title, the part, the count).
     */
    suspend fun split(documentId: DocumentId, titleTemplate: String): OsResult<List<DocumentId>>
}
