// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.PageTrash
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Pages in Trash (Milestone R D3), contributed by the document feature because a page belongs to its document. The camera's
 * tray writes its deleted pages under the same kind, so one handler puts back a page from either.
 */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class PageTrashHandler(documents: DocumentRepository) : TrashKindHandler {
    private val pages = PageTrash(documents)

    override val kind: String = TrashKinds.PAGE
    override val labelRes: Int = R.string.os_feature_document_impl_trash_kind_page
    override val filter: TrashFilter = TrashFilter.PAGES

    override suspend fun putBack(item: TrashItem): Boolean = pages.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = pages.deleteForever(item)
}
