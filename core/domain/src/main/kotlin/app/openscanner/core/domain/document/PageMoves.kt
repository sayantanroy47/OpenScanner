// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.domain.stitch.LongStitcher
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.imaging.PixelCodec
import java.io.File

/**
 * What a move, a split, a merge or a stitch did, and how to take it back (M1 1.18-02, 1.18-03).
 *
 * @param document the document the pages are in now (the target of a move, the new document of a split).
 * @param undo puts everything back as it was: each page in its own document at its own place, a document made for the
 *   occasion removed, a merged document back out of the trash, a stitched picture replaced by the pieces it was made of.
 */
class PageMoveResult(
    val document: DocumentId,
    val pageCount: Int,
    val undo: suspend () -> Unit,
)

/**
 * Moving pages between documents, and joining them (FR-EDT-019).
 *
 * - **Move** puts pages at the end of another document.
 * - **Split** is a move into a document made for it: the pages you pick leave this document and become a new one.
 * - **Merge** moves every page of one document to the end of another and puts the emptied document in the trash.
 * - **Stitch** joins overlapping pieces of one long page into a single tall page ([LongStitcher]).
 *
 * Every one of them returns a [PageMoveResult] whose `undo` reverses it exactly: the pages go back to the documents they came
 * from, in the order they were in, and nothing that was made for the operation is left behind. A page's files move with it
 * ([DocumentRepository.movePages]), so its recognised text and thumbnails need no work.
 */
class PageMoves(
    private val repository: DocumentRepository,
    private val processing: ProcessingRequester = ProcessingRequester.None,
    private val codec: PixelCodec? = null,
) {
    /** Moves [pageIds] to the end of [target]. */
    suspend fun move(pageIds: List<PageId>, target: DocumentId): OsResult<PageMoveResult> =
        moveInternal(pageIds, target, createdFor = null)

    /** Moves [pageIds] into a new document called [title] (a split). */
    suspend fun splitOff(pageIds: List<PageId>, title: String): OsResult<PageMoveResult> {
        val first = pageIds.firstNotNullOfOrNull { repository.page(it) } ?: return OsResult.failure(OsError.NotFound)
        val source = repository.document(first.documentId) ?: return OsResult.failure(OsError.NotFound)
        val created = repository.create(
            title = title,
            sourceMode = source.sourceMode,
            docType = source.docType,
            isDraft = false,
        )
        val result = moveInternal(pageIds, created.id, createdFor = created)
        if (!result.isSuccess) repository.purge(created.id)
        return result
    }

    /** Moves every page of [source] to the end of [target] and trashes [source]. */
    suspend fun merge(source: DocumentId, target: DocumentId): OsResult<PageMoveResult> {
        if (source == target) return OsResult.failure(OsError.Failed("error_merge_same"))
        val pageIds = repository.pages(source).map { it.id }
        if (pageIds.isEmpty()) return OsResult.failure(OsError.NotFound)
        val outcome = moveInternal(pageIds, target, createdFor = null)
        val moved = outcome.getOrNull() ?: return OsResult.failure(outcome.errorOrNull() ?: OsError.NotFound)
        repository.trash(source)
        return OsResult.success(
            PageMoveResult(target, moved.pageCount) {
                repository.restore(source)
                moved.undo()
            },
        )
    }

    private suspend fun moveInternal(
        pageIds: List<PageId>,
        target: DocumentId,
        createdFor: Document?,
    ): OsResult<PageMoveResult> {
        val before = pageIds.mapNotNull { repository.page(it) }.filter { it.documentId != target }
        if (before.isEmpty()) return OsResult.failure(OsError.NotFound)
        val sources = before.map { it.documentId }.distinct()
        val orders = sources.associateWith { id -> repository.pages(id).map { it.id } }
        val moved = repository.movePages(before.sortedBy { it.index }.map { it.id }, target).getOrNull()
            ?: return OsResult.failure(OsError.Failed("error_move_pages"))
        sources.forEach(processing::request)
        processing.request(target)
        return OsResult.success(
            PageMoveResult(target, moved.size) {
                before.groupBy { it.documentId }.forEach { (source, pages) ->
                    repository.movePages(pages.sortedBy { it.index }.map { it.id }, source)
                    repository.reorderPages(source, orders.getValue(source))
                    processing.request(source)
                }
                if (createdFor != null) repository.purge(createdFor.id) else processing.request(target)
            },
        )
    }

    /**
     * Joins [pageIds] (two or more pages of one document, in the order the document has them) into one tall page that takes
     * the place of the first, and removes the pieces. Undo puts the pieces back and removes the tall page.
     */
    suspend fun stitch(pageIds: List<PageId>): OsResult<PageMoveResult> {
        val pixelCodec = codec ?: return OsResult.failure(OsError.Failed("stitch_unavailable"))
        val pages = pageIds.mapNotNull { repository.page(it) }.sortedBy { it.index }
        if (pages.size < 2) return OsResult.failure(OsError.Failed("stitch_needs_two"))
        val documentId = pages.first().documentId
        if (pages.any { it.documentId != documentId }) return OsResult.failure(OsError.Failed("stitch_one_document"))

        val pieces = pages.map { page ->
            // What the person sees: the render, with the crop, turn and filter applied; the original if there is none yet.
            val file = File(page.renderPath?.takeIf { File(it).isFile } ?: page.originalPath)
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return OsResult.failure(OsError.NotFound)
            pixelCodec.decode(bytes) ?: return OsResult.failure(OsError.Failed("stitch_unreadable"))
        }
        val joined = try {
            LongStitcher.stitch(pieces)
        } catch (_: OutOfMemoryError) {
            return OsResult.failure(OsError.Failed("stitch_too_big"))
        }
        val image = when (joined) {
            is LongStitcher.Result.Joined -> {
                joined.image
            }

            is LongStitcher.Result.Refused -> {
                val ambiguous = joined.reason == LongStitcher.Failure.AMBIGUOUS_OVERLAP
                return OsResult.failure(OsError.Failed(if (ambiguous) "stitch_ambiguous" else "stitch_no_overlap"))
            }
        }
        val jpeg = pixelCodec.encode(image, STITCH_QUALITY)
            ?: return OsResult.failure(OsError.Failed("stitch_unreadable"))
        val order = repository.pages(documentId).map { it.id }
        val made = repository.addPageFromBytes(documentId, jpeg, image.width, image.height).getOrNull()
            ?: return OsResult.failure(OsError.Failed("stitch_unreadable"))
        // The pieces go the way a deleted page goes (the rows leave, the files stay), so undo is putting rows back; then
        // the tall page, which was added at the end, is moved to where the first piece was.
        val removed = repository.deletePages(pages.map { it.id }).getOrNull().orEmpty()
        val without = order.filter { it !in pageIds }
        val at = order.indexOf(pages.first().id).coerceAtMost(without.size)
        repository.reorderPages(documentId, without.toMutableList().apply { add(at, made.id) })
        processing.request(documentId)
        return OsResult.success(
            PageMoveResult(documentId, 1) {
                repository.deletePage(made.id)
                removed.sortedBy { it.index }.forEach { repository.reinsertPage(it) }
                processing.request(documentId)
            },
        )
    }

    private companion object {
        const val STITCH_QUALITY = 92
    }
}
