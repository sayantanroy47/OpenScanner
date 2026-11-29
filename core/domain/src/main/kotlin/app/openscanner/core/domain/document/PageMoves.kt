// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.data.trash.addPages
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.photo.GlareFusion
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.domain.stitch.LongStitcher
import app.openscanner.core.domain.stitch.TextOverlap
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrPageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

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
    /** For a glare fusion: how much of the glare the result lost, 0 to 1 (M1 1.20-01). Null for everything else. */
    val glareReduction: Float? = null,
    /** The page the operation made, when it made one (a stitch, a fusion). */
    val madePage: PageId? = null,
    /** Puts the pages back. A failure means some of them stayed where the operation put them, and the screen must not say otherwise (A8b-019). */
    val undo: suspend () -> OsResult<Unit>,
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
    /** A page's recognised text when it has been read, which helps a stitch find where pieces meet (M1 1.18-02). */
    private val textOf: suspend (Page) -> OcrPageResult? = { null },
    /**
     * Makes a page's render from its current recipe, so the pieces of a stitch or a glare fusion are what the person sees now;
     * null reads whatever render is on disk.
     */
    private val renderer: PageRenderer? = null,
    /**
     * Where the pieces a stitch or a glare fusion consumes wait for Undo: the Trash, which keeps their files until the
     * purge. Null where there is no Trash, and the pieces then lose their rows only, with their files left on the disk.
     */
    private val trash: TrashRepository? = null,
    /** The name of a piece's Trash row, given the document's title and the page's number (the app passes the localised text). */
    private val pieceTitleTemplate: String = "%1\$s, page %2\$d",
    /**
     * Where the decoding, joining and encoding of a stitch or a glare fusion runs: CPU work, so off the caller's thread. Null uses
     * the shared default pool (building the app's dispatchers here would reach for the main thread, which a host test has not).
     */
    private val dispatchers: AppDispatchers? = null,
) {
    private val cpu get() = dispatchers?.default ?: kotlinx.coroutines.Dispatchers.Default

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
            // The title is worked out from the source (a part's number, a merged name): automatic naming must not replace it.
            lockTitle = true,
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
        // A source that cannot be trashed would stay in the library empty while the merge reported success: the pages go back
        // instead, and the merge fails as a whole.
        repository.trash(source).errorOrNull()?.let { error ->
            moved.undo()
            return OsResult.failure(error)
        }
        return OsResult.success(
            PageMoveResult(target, moved.pageCount) {
                val back = repository.restore(source)
                val pages = moved.undo()
                if (!back.isSuccess) back else pages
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
                val errors = before.groupBy { it.documentId }.map { (source, pages) ->
                    val back = repository.movePages(pages.sortedBy { it.index }.map { it.id }, source).errorOrNull()
                    val order = repository.reorderPages(source, orders.getValue(source)).errorOrNull()
                    processing.request(source)
                    back ?: order
                }
                val removed = if (createdFor != null) {
                    repository.purge(createdFor.id).errorOrNull()
                } else {
                    processing.request(target)
                    null
                }
                (errors + removed).filterNotNull().firstOrNull()?.let { OsResult.failure<Unit>(it) } ?: OsResult.success(Unit)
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

        val joined = withContext(cpu) { joinPieces(pages, pixelCodec) }
        val image = joined.getOrNull() ?: return OsResult.failure(joined.errorOrNull() ?: OsError.NotFound)
        return replaceWithOne(pages, image, pixelCodec, "stitch_unreadable", glareReduction = null)
    }

    /**
     * Reads, decodes and joins the pieces of a stitch: the heavy part of [stitch], which runs on the default dispatcher.
     * A failure is returned, not thrown, so [stitch] can say what went wrong.
     */
    private suspend fun joinPieces(pages: List<Page>, pixelCodec: PixelCodec): OsResult<PixelImage> {
        // Every piece is held decoded at once, and the tall picture beside them: a roll that plainly cannot fit in the memory left
        // is refused before anything is decoded, rather than after the heap has been filled and the rest of the app starved.
        if (!fitsInMemory(pages)) return OsResult.failure(OsError.Failed("stitch_too_big"))
        // Decoding every piece at once is the heavy part, so an out-of-memory here is the answer "too big", not a crash.
        val pieces = try {
            pages.map { page ->
                val bytes = pictureBytes(page)
                    ?: return OsResult.failure(OsError.NotFound)
                pixelCodec.decode(bytes) ?: return OsResult.failure(OsError.Failed("stitch_unreadable"))
            }
        } catch (_: OutOfMemoryError) {
            return OsResult.failure(OsError.Failed("stitch_too_big"))
        }
        // Where the text says each pair of pieces meets, for the joins the pixels cannot decide on their own.
        val texts = pages.map { textOrNull(it) }
        val hints = (0 until pages.size - 1).map { i ->
            val upper = texts[i] ?: return@map null
            val lower = texts[i + 1] ?: return@map null
            TextOverlap.estimate(upper, lower, pieces[i].height, pieces[i + 1].height)
        }
        val joined = try {
            LongStitcher.stitch(pieces, hints)
        } catch (_: OutOfMemoryError) {
            return OsResult.failure(OsError.Failed("stitch_too_big"))
        }
        return when (joined) {
            is LongStitcher.Result.Joined -> {
                OsResult.success(joined.image)
            }

            is LongStitcher.Result.Refused -> {
                val ambiguous = joined.reason == LongStitcher.Failure.AMBIGUOUS_OVERLAP
                OsResult.failure(OsError.Failed(if (ambiguous) "stitch_ambiguous" else "stitch_no_overlap"))
            }
        }
    }

    /**
     * Whether the pieces of a stitch, decoded, and the picture made of them fit in the memory this process has left. A page
     * whose size is not known yet is not counted, and the out-of-memory catch around the decode still answers for it.
     */
    private fun fitsInMemory(pages: List<Page>): Boolean {
        val pixels = pages.sumOf { it.width.toLong().coerceAtLeast(0) * it.height.toLong().coerceAtLeast(0) }
        // Three bytes a pixel for the pieces, three for the result, and the grey planes the search makes.
        val needed = pixels * BYTES_PER_STITCHED_PIXEL
        val runtime = Runtime.getRuntime()
        val left = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        return needed <= left
    }

    /**
     * Combines [pageIds] (two to four shots of one picture, in the order the document has them) into one page without the
     * glare any one of them has (M1 1.20-01, FR-CAP-022). The result takes the place of the first shot, which is the one kept
     * where it is clean; the shots go. Undo puts the shots back and removes the combined page.
     */
    suspend fun fuseGlare(pageIds: List<PageId>): OsResult<PageMoveResult> {
        val pixelCodec = codec ?: return OsResult.failure(OsError.Failed("glare_unavailable"))
        val pages = pageIds.mapNotNull { repository.page(it) }.sortedBy { it.index }
        if (pages.size < 2) return OsResult.failure(OsError.Failed("glare_needs_two"))
        val documentId = pages.first().documentId
        if (pages.any { it.documentId != documentId }) return OsResult.failure(OsError.Failed("glare_one_document"))

        val combined = withContext(cpu) { fuseShots(pages, pixelCodec) }
        val fused = combined.getOrNull() ?: return OsResult.failure(combined.errorOrNull() ?: OsError.NotFound)
        return replaceWithOne(pages, fused.image, pixelCodec, "glare_unreadable", fused.report.reduction)
    }

    /**
     * Reads, decodes and fuses the shots of a glare fusion: the heavy part of [fuseGlare], which runs on the default
     * dispatcher. A failure is returned, not thrown, so [fuseGlare] can say what went wrong.
     */
    private suspend fun fuseShots(pages: List<Page>, pixelCodec: PixelCodec): OsResult<GlareFusion.Result.Fused> {
        val shots = try {
            pages.map { page ->
                val bytes = pictureBytes(page)
                    ?: return OsResult.failure(OsError.NotFound)
                // Each shot is brought to the fusion's working size as soon as it is decoded, so the full-size picture is let go before
                // the next shot is decoded: one full-size shot is held at a time, not four (R02-015).
                val shot = pixelCodec.decode(bytes) ?: return OsResult.failure(OsError.Failed("glare_unreadable"))
                GlareFusion.working(shot)
            }
        } catch (_: OutOfMemoryError) {
            return OsResult.failure(OsError.Failed("glare_too_big"))
        }
        val fused = try {
            GlareFusion.fuse(shots)
        } catch (_: OutOfMemoryError) {
            return OsResult.failure(OsError.Failed("glare_too_big"))
        }
        return when (fused) {
            is GlareFusion.Result.Fused -> {
                OsResult.success(fused)
            }

            is GlareFusion.Result.Refused -> {
                val key = if (fused.reason == GlareFusion.Failure.DO_NOT_MATCH) "glare_no_match" else "glare_shapes"
                OsResult.failure(OsError.Failed(key))
            }
        }
    }

    /**
     * The file a page's picture is read from: its render made from its current recipe when this instance can make one, so an edit
     * made a moment ago is in it. Otherwise the render already on disk, and the original when there is none yet.
     */
    private suspend fun pictureFile(page: Page): File {
        renderer?.render(page)?.getOrNull()?.let { return File(it.path) }
        return File(page.renderPath?.takeIf { File(it).isFile } ?: page.originalPath)
    }

    /** The bytes of a page's picture, or null when they cannot be read. A cancellation is not an unreadable page: it reaches the caller. */
    private suspend fun pictureBytes(page: Page): ByteArray? = try {
        pictureFile(page).readBytes()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        null
    }

    /** The recognised text of a page, or null. A cancellation reaches the caller, as [pictureBytes]. */
    private suspend fun textOrNull(page: Page): OcrPageResult? = try {
        textOf(page)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        null
    }

    /**
     * Files [image] as a page that takes the place of the first of [pages], and removes them all, with an undo.
     *
     * The pieces were read from their renders, which already have their crop, turn and filter applied, so the combined page
     * takes no filter of its own: filtering it again would darken or flatten a picture twice.
     */
    private suspend fun replaceWithOne(
        pages: List<Page>,
        image: PixelImage,
        pixelCodec: PixelCodec,
        failure: String,
        glareReduction: Float?,
    ): OsResult<PageMoveResult> {
        val documentId = pages.first().documentId
        val jpeg = withContext(cpu) { pixelCodec.encode(image, STITCH_QUALITY) }
            ?: return OsResult.failure(OsError.Failed(failure))
        val order = repository.pages(documentId).map { it.id }
        val made = repository.addPageFromBytes(documentId, jpeg, image.width, image.height).getOrNull()
            ?: return OsResult.failure(OsError.Failed(failure))
        // A new page whose filter cannot be written would be filtered twice, so it does not stay: the operation fails whole.
        repository.updateRecipe(made.id, made.recipe.copy(filter = FilterRef(id = FilterIds.ORIGINAL))).errorOrNull()?.let { error ->
            repository.deletePage(made.id)
            processing.request(documentId)
            return OsResult.failure(error)
        }
        val ids = pages.map { it.id }
        // The new page, added at the end, takes the place of the first piece. The order is written while the pieces are still in
        // the document, and it names every page (the pieces last, to be removed), so no position is taken twice. A failed write
        // leaves the document as it was, with the new page taken out again.
        val without = order.filter { it !in ids }
        val at = order.indexOf(pages.first().id).coerceAtMost(without.size)
        val placed = without.toMutableList().apply { add(at, made.id) } + ids
        repository.reorderPages(documentId, placed).errorOrNull()?.let { error ->
            repository.deletePage(made.id)
            processing.request(documentId)
            return OsResult.failure(error)
        }
        // The pieces go to Trash before their rows leave, as a deleted page does: the Trash keeps their files until the
        // purge, and Undo puts them back from there. Without a Trash the rows go and the files stay, and undo puts rows back.
        val title = repository.document(documentId)?.title.orEmpty()
        val gone = ids.mapNotNull { repository.page(it) }
        val trashed = trash?.addPages(gone) { page ->
            String.format(Locale.getDefault(), pieceTitleTemplate, title, page.index + 1)
        }?.map { it.id }
        val deleted = repository.deletePages(ids)
        val removed = deleted.getOrNull()
        if (removed == null) {
            // The pieces could not leave the document: they must not also sit in Trash, and the new page must not stay beside
            // them. Putting each Trash row back is a no-op for a piece still in place and restores one the failed delete took.
            trashed?.forEach { trash?.putBack(it) }
            repository.deletePage(made.id)
            // The pieces are back in their own places, and so is the order they had.
            repository.reorderPages(documentId, order)
            processing.request(documentId)
            return OsResult.failure(deleted.errorOrNull() ?: OsError.Failed(failure))
        }
        processing.request(documentId)
        return OsResult.success(
            PageMoveResult(
                document = documentId,
                pageCount = 1,
                glareReduction = glareReduction,
                madePage = made.id,
                undo = {
                    val deleted = repository.deletePage(made.id)
                    val restored = if (trashed == null) {
                        removed.sortedBy { it.index }.map { repository.reinsertPage(it) }.firstOrNull { !it.isSuccess }
                            ?: OsResult.success(Unit)
                    } else {
                        // In the order the pieces were added to Trash, which is their order in the document.
                        val back = trashed.map { trash?.putBack(it) ?: false }
                        if (back.all { it }) OsResult.success(Unit) else OsResult.failure(OsError.Failed("error_undo_failed"))
                    }
                    // The pieces come back at the places they held when they were removed, which the new page's place has since
                    // shifted, so the order the document had before the stitch is written back once they are in.
                    val inOrder = if (restored.isSuccess) repository.reorderPages(documentId, order) else restored
                    processing.request(documentId)
                    if (!deleted.isSuccess) deleted else inOrder
                },
            ),
        )
    }

    private companion object {
        const val STITCH_QUALITY = 92

        /** The pieces and the result at three bytes a pixel each, and a grey plane for two pieces at a time. */
        const val BYTES_PER_STITCHED_PIXEL = 8L
    }
}
