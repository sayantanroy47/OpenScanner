// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId

/** Draws no page pictures: every page is paper, which is what the ViewModel tests need. */
internal object NoPageThumbnails : PageThumbnails {
    override suspend fun picture(documentId: DocumentId, password: String?, pageIndex: Int, widthPx: Int): String? = null
}
