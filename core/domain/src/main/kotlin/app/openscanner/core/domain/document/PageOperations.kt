// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.InpaintOp
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.RotationSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The way back from one page operation (FR-UX-005, M1 1.5-12).
 *
 * A token is a promise made at the moment of the operation: it holds what the page was, so that `undo` can put it
 * back without asking the screen what to restore. Screens hold the latest token and offer it in a snackbar; one that
 * is never used is simply dropped, and nothing is lost by that because the operation itself already happened.
 */
class UndoToken(
    /** What was done, for the snackbar: the screen turns this key into a sentence. */
    val operation: Operation,
    private val restore: suspend () -> Unit,
) {
    enum class Operation { ROTATE, RESET, MOVE, DUPLICATE, CROP, DELETE, FILTER, CLEANUP }

    suspend fun undo() = restore()
}

/**
 * Page operations that can each be undone.
 *
 * Every function does its work, then returns the [UndoToken] that reverses it, and asks for the document to be
 * processed again so the thumbnails follow. The recipe-only operations (rotate, reset, crop, filter) are free to
 * reverse because a recipe is a value: the token holds the old one. Delete is the one that touches files, and it
 * removes only the row, leaving the page's folder where it is, so reversing it is putting the row back. Nothing reclaims
 * that folder while its document lives (`CapturePersistence.reconcileAtStartup` sweeps whole document folders, not page
 * folders); it goes when the document is deleted for good.
 */
class PageOperations(
    private val repository: DocumentRepository,
    private val processing: ProcessingRequester = ProcessingRequester.None,
) {
    private val writes: Mutex = recipeWrites

    /**
     * Turns the page a quarter turn [degrees] (90 or -90) and returns its undo. What the eraser rubbed out turns with it: the
     * eraser works on the turned picture, so its strokes are turned too (M1 1.19-02).
     */
    suspend fun rotate(pageId: PageId, degrees: Int): OsResult<UndoToken> {
        val page = repository.page(pageId)
        val aspect = if (page != null && page.width > 0 && page.height > 0) page.width.toFloat() / page.height else 1f
        return changeRecipe(pageId, UndoToken.Operation.ROTATE) { recipe ->
            recipe.copy(
                rotation = ((recipe.rotation + degrees) % FULL_TURN + FULL_TURN) % FULL_TURN,
                // A turn the user made is theirs: the orientation model must never turn the page back.
                rotationSource = RotationSource.USER,
                ops = recipe.ops.map { op -> if (op.op in BRUSH_OPS) turnedBrush(op, degrees, aspect) else op },
            )
        }
    }

    private fun turnedBrush(op: RecipeOp, degrees: Int, aspect: Float): RecipeOp {
        val paths = op.parameters[InpaintOp.PATHS] ?: return op
        val turned = BrushPaths.turned(BrushPaths.decode(paths), degrees, aspect)
        return op.copy(parameters = op.parameters + (InpaintOp.PATHS to BrushPaths.encode(turned)))
    }

    /** Throws away every edit on the page, back to the original (FR-EDT-007). */
    suspend fun resetEdits(pageId: PageId): OsResult<UndoToken> =
        changeRecipe(pageId, UndoToken.Operation.RESET) { recipe ->
            // Back to as captured includes not letting the model turn the page again behind the back of the person who reset it.
            Recipe(quad = recipe.capturedQuad, capturedQuad = recipe.capturedQuad, orientationChecked = true)
        }

    /**
     * Puts the recipe operation [op] on the page, or takes the one with [opId] off when [op] is null (M1 1.17-01). An
     * operation of the same id is replaced rather than added twice, so switching one on again is a no-op.
     */
    suspend fun setOp(pageId: PageId, opId: String, op: RecipeOp?): OsResult<UndoToken> =
        changeRecipe(pageId, UndoToken.Operation.CLEANUP) { recipe ->
            val others = recipe.ops.filterNot { it.op == opId }
            recipe.copy(ops = if (op == null) others else others + op)
        }

    /** Replaces the whole recipe. A screen should prefer [updateRecipe], which cannot write back a copy older than the store's. */
    suspend fun commitRecipe(pageId: PageId, recipe: Recipe, operation: UndoToken.Operation): OsResult<UndoToken> =
        changeRecipe(pageId, operation) { recipe }

    /**
     * Changes the stored recipe with [change], which is what committing a crop, a filter or a paper size does. The change is applied
     * to the recipe as stored at the moment of writing, so a turn or a clean-up written a moment earlier is kept: committing a
     * screen's own copy of the recipe wrote an older turn back, and a page turned just before Save came out unturned.
     */
    suspend fun updateRecipe(pageId: PageId, operation: UndoToken.Operation, change: (Recipe) -> Recipe): OsResult<UndoToken> =
        changeRecipe(pageId, operation, change)

    /**
     * Gives every page in [pageIds] the same filter and sliders, behind one undo (FR-EDT-006, M1 1.6-04).
     *
     * The token holds each page's own previous recipe, so undoing puts back what each page had - pages that began
     * with different looks do not all come back with the same one.
     */
    suspend fun applyLook(
        pageIds: List<PageId>,
        filter: FilterRef,
        adjust: Adjustments,
        /**
         * The clean-up operations to carry too (M1 1.17): each page keeps its own eraser strokes, which belong to its picture,
         * and takes every other operation from these. Null leaves each page's operations as they are.
         */
        ops: List<app.openscanner.core.model.RecipeOp>? = null,
    ): OsResult<UndoToken> = writes.withLock {
        // Each page is read and written under the lock, as changeRecipe does: a turn or a crop saved while this runs must not be
        // written back over with a recipe read before it.
        val before = pageIds.mapNotNull { repository.page(it) }
        if (before.isEmpty()) return@withLock OsResult.failure(OsError.NotFound)
        val written = ArrayList<Pair<Page, Recipe>>(before.size)
        before.forEach { page ->
            val pageOps = if (ops == null) {
                page.recipe.ops
            } else {
                ops.filterNot { it.op in BRUSH_OPS } +
                    page.recipe.ops.filter { it.op in BRUSH_OPS }
            }
            val next = page.recipe.copy(filter = filter, adjust = adjust, ops = pageOps)
            val error = repository.updateRecipe(page.id, next).errorOrNull()
            if (error != null) {
                // All or nothing: the pages already given the look go back to what they had, so a failure part way does not
                // leave a half-changed selection that no undo can reach.
                written.forEach { (done, _) -> repository.updateRecipe(done.id, done.recipe) }
                return@withLock OsResult.failure(error)
            }
            written += page to next
        }
        val documents = before.map { it.documentId }.distinct()
        documents.forEach(processing::request)
        OsResult.success(
            UndoToken(UndoToken.Operation.FILTER) {
                written.forEach { (page, applied) -> revert(page.id, applied, page.recipe) }
                documents.forEach(processing::request)
            },
        )
    }

    /** Moves the page [delta] places within its document. */
    suspend fun move(documentId: DocumentId, pageId: PageId, delta: Int): OsResult<UndoToken> {
        val before = repository.pages(documentId).map { it.id }
        val from = before.indexOf(pageId)
        if (from < 0) return OsResult.failure(OsError.NotFound)
        val to = (from + delta).coerceIn(0, before.lastIndex)
        if (to == from) return OsResult.failure(OsError.Failed("error_nothing_to_do"))
        val after = before.toMutableList().apply { add(to, removeAt(from)) }
        repository.reorderPages(documentId, after).errorOrNull()?.let { return OsResult.failure(it) }
        processing.request(documentId)
        return OsResult.success(
            UndoToken(UndoToken.Operation.MOVE) {
                repository.reorderPages(documentId, before)
                processing.request(documentId)
            },
        )
    }

    /** Copies the page next to itself; the undo removes the copy. */
    suspend fun duplicate(pageId: PageId): OsResult<UndoToken> {
        val copy = repository.duplicatePage(pageId).getOrNull()
            ?: return OsResult.failure(OsError.Failed("error_duplicate_page"))
        processing.request(copy.documentId)
        return OsResult.success(
            UndoToken(UndoToken.Operation.DUPLICATE) {
                // Nothing brings the copy back, so its files go with its row: keeping them would leave a folder no page names.
                repository.deletePage(copy.id)
                processing.request(copy.documentId)
            },
        )
    }

    /** Deletes the page's row, keeping its files; the undo puts the row back where it was. */
    suspend fun delete(pageId: PageId): OsResult<UndoToken> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        val removed = repository.deletePages(listOf(pageId))
        removed.errorOrNull()?.let { return OsResult.failure(it) }
        processing.request(page.documentId)
        return OsResult.success(
            UndoToken(UndoToken.Operation.DELETE) {
                repository.reinsertPage(page)
                processing.request(page.documentId)
            },
        )
    }

    private suspend fun changeRecipe(
        pageId: PageId,
        operation: UndoToken.Operation,
        change: (Recipe) -> Recipe,
    ): OsResult<UndoToken> = writes.withLock {
        // One read-and-write at a time: two operations started together (a filter settling while a turn is written) would each
        // read the same recipe and the second write would undo the first.
        val page: Page = repository.page(pageId) ?: return@withLock OsResult.failure(OsError.NotFound)
        val previous = page.recipe
        val applied = change(previous)
        repository.updateRecipe(pageId, applied).errorOrNull()?.let { return@withLock OsResult.failure(it) }
        processing.request(page.documentId)
        OsResult.success(
            UndoToken(operation) {
                revert(pageId, applied, previous)
                processing.request(page.documentId)
            },
        )
    }

    /**
     * Takes back the change from [previous] to [applied], and only that change, under the recipe lock.
     *
     * The undo of a crop must not also take back the look chosen after it: writing the whole old recipe did, because the old
     * recipe still held the old look. So each part of the recipe that the operation changed goes back to what it was, unless it
     * has been changed again since, and every other part is left as it is stored now.
     */
    private suspend fun revert(pageId: PageId, applied: Recipe, previous: Recipe) {
        writes.withLock {
            val current = repository.page(pageId)?.recipe ?: return@withLock
            repository.updateRecipe(pageId, reverted(current, applied, previous))
        }
    }
}

/** [current] with each part that went from [previous] to [applied], and has not changed since, put back to [previous]. */
internal fun reverted(current: Recipe, applied: Recipe, previous: Recipe): Recipe {
    fun <T> part(of: (Recipe) -> T): T {
        val now = of(current)
        return if (of(applied) != of(previous) && now == of(applied)) of(previous) else now
    }
    return current.copy(
        quad = part { it.quad },
        capturedQuad = part { it.capturedQuad },
        rotation = part { it.rotation },
        straighten = part { it.straighten },
        rotationSource = part { it.rotationSource },
        orientationChecked = part { it.orientationChecked },
        pageSize = part { it.pageSize },
        filter = part { it.filter },
        adjust = part { it.adjust },
        ops = part { it.ops },
        unknownOps = part { it.unknownOps },
    )
}

private const val FULL_TURN = 360

/**
 * The lock every read-modify-write of a page's recipe takes, shared by the page operations and the pipeline's own orientation
 * write. One lock for the process, because those are built as separate objects: a lock per object would let a turn written by
 * the pipeline and a crop written by the review screen each read the same recipe, and the second write would undo the first.
 */
internal val recipeWrites = Mutex()

/** The operations whose strokes belong to the picture they were drawn on, so they turn with it and stay with their page. */
private val BRUSH_OPS = setOf(RecipeOpIds.INPAINT, RecipeOpIds.BLUR)
