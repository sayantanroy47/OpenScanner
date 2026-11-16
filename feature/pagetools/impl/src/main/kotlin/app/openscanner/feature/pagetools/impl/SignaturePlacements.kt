// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/**
 * The signature placements of a document, as the page organizer needs them to follow the pages it reorders, removes or turns (X7-006).
 * The signature library keeps them; this is the one part of it the organizer asks for.
 */
interface SignaturePlacements {
    suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord>

    /** Saves [record] at its new page; the id is the same, so the placement moves rather than a copy being made. */
    suspend fun move(record: SignaturePlacementRecord)

    suspend fun remove(id: String)
}

@ContributesBinding(AppScope::class, binding = binding<SignaturePlacements>())
@Inject
class LibrarySignaturePlacements(private val signatures: SignatureRepository) : SignaturePlacements {
    override suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord> = signatures.placements(documentId)

    override suspend fun move(record: SignaturePlacementRecord) = signatures.savePlacement(record)

    override suspend fun remove(id: String) = signatures.removePlacement(id)
}

/**
 * Where the placements of a document go when its pages are reordered, removed or turned (X7-006).
 *
 * A page kept in place or moved takes its placements to its new position. A removed page takes its placements with it. A turned page's
 * placements are taken off rather than turned with it: a placement is kept in the page's own corners, and turning those is not done here,
 * so the person places the signature again. [Result.turnedOff] counts those, so the screen can say so.
 */
internal object SignaturePlacementRemap {
    class Result(
        /** Placements that now sit on a different page of the saved document, with their new page index. */
        val moved: List<SignaturePlacementRecord>,
        /** The ids of placements that no longer have a page to sit on, or whose page was turned. */
        val removedIds: List<String>,
        /** How many of [removedIds] were on a turned page, not a removed one. */
        val turnedOff: Int,
    )

    /**
     * [pages] is the order the document is saved in. [fileRotationOf] is the turn a page of the document has in its own file, so a page
     * whose turn now differs from it has been turned by the person.
     */
    fun remap(
        placements: List<SignaturePlacementRecord>,
        pages: List<OutputPage>,
        fileRotationOf: (sourceIndex: Int) -> Int,
    ): Result {
        // An old page's new position, for the pages of this document only: a page from another document or a blank has none.
        val newPositionOf = HashMap<Int, Int>()
        val turned = HashSet<Int>()
        pages.forEachIndexed { newIndex, page ->
            if (!page.isOwn) return@forEachIndexed
            newPositionOf[page.sourceIndex] = newIndex
            if (page.rotation != fileRotationOf(page.sourceIndex)) turned += page.sourceIndex
        }
        val moved = ArrayList<SignaturePlacementRecord>()
        val removedIds = ArrayList<String>()
        var turnedOff = 0
        for (placement in placements) {
            val newIndex = newPositionOf[placement.pageIndex]
            when {
                placement.pageIndex in turned -> {
                    removedIds += placement.id
                    turnedOff++
                }

                newIndex == null -> {
                    removedIds += placement.id
                }

                newIndex != placement.pageIndex -> {
                    moved += placement.copy(pageIndex = newIndex)
                }
            }
        }
        return Result(moved, removedIds, turnedOff)
    }
}
