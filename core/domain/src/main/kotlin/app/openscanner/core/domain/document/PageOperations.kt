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
    private val restore: suspend () -> OsResult<Unit>,
) {
    enum class Operation { ROTATE, RESET, MOVE, DUPLICATE, CROP, DELETE, FILTER, CLEANUP, PAPER }

    /**
     * Puts the page back the way it was. A failure means the page was not put back, so the screen must say the undo failed rather
     * than say it was undone (A8b-019).
     */
    suspend fun undo(): OsResult<Unit> = restore()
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
        val aspect = aspectOf(repository.page(pageId))
        return changeRecipe(pageId, UndoToken.Operation.ROTATE) { recipe ->
            // A turn the user made is theirs: the orientation model must never turn the page back.
            turned(recipe, degrees, aspect).copy(rotationSource = RotationSource.USER)
        }
    }

    /**
     * Turns the page [clockwise] (90, 180 or 270) because its text reads upright that way (A3-003, round 3): the same turn as
     * [rotate], strokes included, but the recogniser's and not the person's. It is written only while the turn is still the
     * models' to set ([RotationSource.AUTO]) and the recogniser has not turned this page before ([Recipe.textTurnChecked]), so a
     * person's own turn is never overwritten and a page is never turned twice. There is no undo token and no processing request:
     * the pipeline that read the text renders the page again itself. Returns true when the page was turned.
     */
    suspend fun turnUprightForText(pageId: PageId, clockwise: Int): Boolean = writes.withLock {
        if (clockwise % QUARTER_TURN != 0 || Math.floorMod(clockwise, FULL_TURN) == 0) return@withLock false
        val page = repository.page(pageId) ?: return@withLock false
        if (page.recipe.rotationSource != RotationSource.AUTO || page.recipe.textTurnChecked) return@withLock false
        var turnedNow = false
        // Read and written under the repository's per-page recipe lock (R03a-014), so a crop written meanwhile is not lost. The checks
        // are made again on the recipe read there. Settled on its own, like the orientation model's turn: the document was not edited,
        // so its "changed" time stays.
        val written = repository.transformRecipe(pageId, touch = false) { current ->
            if (current.rotationSource != RotationSource.AUTO || current.textTurnChecked) {
                current
            } else {
                turnedNow = true
                turned(current, clockwise, aspectOf(page)).copy(orientationChecked = true, textTurnChecked = true)
            }
        }
        written.isSuccess && turnedNow
    }

    private fun aspectOf(page: Page?): Float =
        if (page != null && page.width > 0 && page.height > 0) page.width.toFloat() / page.height else 1f

    /** [recipe] turned by [degrees] clockwise, with what the eraser and the blur brush drew turned with it (M1 1.19-02). */
    private fun turned(recipe: Recipe, degrees: Int, aspect: Float): Recipe = recipe.copy(
        rotation = Math.floorMod(recipe.rotation + degrees, FULL_TURN),
        ops = recipe.ops.map { op -> if (op.op in BRUSH_OPS) turnedBrush(op, degrees, aspect) else op },
    )

    private fun turnedBrush(op: RecipeOp, degrees: Int, aspect: Float): RecipeOp {
        val paths = op.parameters[InpaintOp.PATHS] ?: return op
        val turned = BrushPaths.turned(BrushPaths.decode(paths), degrees, aspect)
        return op.copy(parameters = op.parameters + (InpaintOp.PATHS to BrushPaths.encode(turned)))
    }

    /** Throws away every edit on the page, back to the original (FR-EDT-007). */
    suspend fun resetEdits(pageId: PageId): OsResult<UndoToken> =
        changeRecipe(pageId, UndoToken.Operation.RESET) { recipe ->
            // Back to as captured includes not letting the model turn the page again behind the back of the person who reset it.
            Recipe(
                quad = recipe.capturedQuad,
                capturedQuad = recipe.capturedQuad,
                // The camera's focal length is a fact about the photograph, not an edit: dropping it changed the page's shape.
                focalOfLongEdge = recipe.focalOfLongEdge,
                orientationChecked = true,
                textTurnChecked = true,
            )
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
     * Only the look is carried. Each page keeps its own clean-up: its crop, its eraser and blur strokes, and its other
     * operations belong to that page's picture, so a look chosen for the whole document never replaces them (A8-017).
     *
     * The token holds each page's own previous recipe, so undoing puts back what each page had - pages that began
     * with different looks do not all come back with the same one.
     */
    suspend fun applyLook(pageIds: List<PageId>, filter: FilterRef, adjust: Adjustments): OsResult<UndoToken> = writes.withLock {
        // Each page is read and written under the lock, as changeRecipe does: a turn or a crop saved while this runs must not be
        // written back over with a recipe read before it.
        val before = pageIds.mapNotNull { repository.page(it) }
        if (before.isEmpty()) return@withLock OsResult.failure(OsError.NotFound)
        // Each page: the recipe it had and the one it has now, read and written under the page's lock by transformRecipe.
        val written = ArrayList<Triple<PageId, Recipe, Recipe>>(before.size)
        before.forEach { page ->
            var previous: Recipe? = null
            var applied: Recipe? = null
            val error = repository.transformRecipe(page.id) { current ->
                previous = current
                current.copy(filter = filter, adjust = adjust).also { applied = it }
            }.errorOrNull()
            if (error != null) {
                // All or nothing: the pages already given the look go back to what they had, so a failure part way does not
                // leave a half-changed selection that no undo can reach.
                written.forEach { (done, was, _) -> repository.transformRecipe(done) { was } }
                return@withLock OsResult.failure(error)
            }
            written += Triple(page.id, checkNotNull(previous), checkNotNull(applied))
        }
        val documents = before.map { it.documentId }.distinct()
        documents.forEach(processing::request)
        OsResult.success(
            UndoToken(UndoToken.Operation.FILTER) {
                val reverted = written.map { (page, was, now) -> revert(page, now, was) }
                documents.forEach(processing::request)
                firstFailure(reverted)
            },
        )
    }

    /**
     * Moves the page [delta] places within its document. Read and write happen under the recipe lock, so two moves started by quick
     * taps each see the order the other left: a second tap moves the page again instead of repeating the first move.
     */
    suspend fun move(documentId: DocumentId, pageId: PageId, delta: Int): OsResult<UndoToken> = writes.withLock {
        val before = repository.pages(documentId).map { it.id }
        val from = before.indexOf(pageId)
        if (from < 0) return@withLock OsResult.failure(OsError.NotFound)
        val to = (from + delta).coerceIn(0, before.lastIndex)
        if (to == from) return@withLock OsResult.failure(OsError.Failed("error_nothing_to_do"))
        val after = before.toMutableList().apply { add(to, removeAt(from)) }
        repository.reorderPages(documentId, after).errorOrNull()?.let { return@withLock OsResult.failure(it) }
        processing.request(documentId)
        OsResult.success(
            UndoToken(UndoToken.Operation.MOVE) {
                writes.withLock {
                    val back = repository.reorderPages(documentId, before)
                    processing.request(documentId)
                    back
                }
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
                val removed = repository.deletePage(copy.id)
                processing.request(copy.documentId)
                removed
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
                val back = repository.reinsertPage(page)
                processing.request(page.documentId)
                back
            },
        )
    }

    private suspend fun changeRecipe(
        pageId: PageId,
        operation: UndoToken.Operation,
        change: (Recipe) -> Recipe,
    ): OsResult<UndoToken> = writes.withLock {
        // One read-and-write at a time: two operations started together (a filter settling while a turn is written) would each
        // read the same recipe and the second write would undo the first. The read, the change and the write go through the
        // repository's transformRecipe, which holds the same per-page lock as every other recipe write (a crop saved by the
        // capture path, for one), so no write made elsewhere can fall between this read and this write.
        val page: Page = repository.page(pageId) ?: return@withLock OsResult.failure(OsError.NotFound)
        var previous: Recipe? = null
        var applied: Recipe? = null
        repository.transformRecipe(pageId) { current ->
            previous = current
            change(current).also { applied = it }
        }.errorOrNull()?.let { return@withLock OsResult.failure(it) }
        val before = checkNotNull(previous)
        val after = checkNotNull(applied)
        processing.request(page.documentId)
        OsResult.success(
            UndoToken(operation) {
                val back = revert(pageId, after, before)
                processing.request(page.documentId)
                back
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
    private suspend fun revert(pageId: PageId, applied: Recipe, previous: Recipe): OsResult<Unit> = writes.withLock {
        // Read and written under the repository's per-page lock, as changeRecipe is: a write made between the read and the write
        // would otherwise be overwritten by the undo.
        repository.transformRecipe(pageId) { current -> reverted(current, applied, previous) }
    }
}

/** The first failure among [results], or a success when none failed: an undo of several writes failed if any of them did. */
private fun firstFailure(results: List<OsResult<Unit>>): OsResult<Unit> =
    results.firstOrNull { !it.isSuccess } ?: OsResult.success(Unit)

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
        textTurnChecked = part { it.textTurnChecked },
        pageSize = part { it.pageSize },
        filter = part { it.filter },
        adjust = part { it.adjust },
        ops = part { it.ops },
        unknownOps = part { it.unknownOps },
    )
}

private const val FULL_TURN = 360
private const val QUARTER_TURN = 90

/**
 * The lock every read-modify-write of a page's recipe takes, shared by the page operations and the pipeline's own orientation
 * write. One lock for the process, because those are built as separate objects: a lock per object would let a turn written by
 * the pipeline and a crop written by the review screen each read the same recipe, and the second write would undo the first.
 */
internal val recipeWrites = Mutex()

/** The operations whose strokes belong to the picture they were drawn on, so they turn with it and stay with their page. */
private val BRUSH_OPS = setOf(RecipeOpIds.INPAINT, RecipeOpIds.BLUR)
