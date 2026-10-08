// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The review screen's state (FR-CAP-004, FR-EDT-001..003).
 *
 * A review session is per page, not per document: the user crops one page, checks it, moves on. The
 * page's recipe is the only state that changes, which is what keeps this screen honest - it edits the
 * recipe and never the pixels (ARD 7.2).
 */
data class ReviewUiState(
    val loading: Boolean = true,
    val documentId: DocumentId? = null,
    val pages: List<Page> = emptyList(),
    val currentIndex: Int = 0,
    /** The crop being edited, which is the current page's recipe until the user lets go. */
    val quad: Quad = Quad.FULL,
    /** The image the editor draws, which is the original while cropping and the render afterwards. */
    val imagePath: String? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    /** True while a render is in flight, so the screen can show progress rather than a stale image. */
    val rendering: Boolean = false,
    val messageKey: String? = null,
    /** The filter applied to the current page (FR-EDT-004). */
    val filter: FilterRef = FilterRef(),
    /** The current page's slider values (FR-EDT-005). */
    val adjustments: Adjustments = Adjustments(),
) {
    val currentPage: Page? get() = pages.getOrNull(currentIndex)
    val pageCount: Int get() = pages.size
    val hasPages: Boolean get() = pages.isNotEmpty()
}

sealed interface ReviewAction {
    data class SelectPage(val index: Int) : ReviewAction
    data class SetQuad(val quad: Quad) : ReviewAction

    /** Applies a filter; the page is re-rendered so the user sees the result (FR-EDT-004). */
    data class SetFilter(val filterId: String) : ReviewAction

    /** Changes the sliders. Debounced by the screen, because a drag emits a value per frame. */
    data class SetAdjustments(val adjustments: Adjustments) : ReviewAction

    /** Re-renders the current page, which is what commits a filter or slider change. */
    data object Render : ReviewAction
    data object ResetCrop : ReviewAction
    data object ExpandCrop : ReviewAction
    data object RotateClockwise : ReviewAction
    data object CommitCrop : ReviewAction
    data object DeleteCurrent : ReviewAction
    data class MoveCurrent(val direction: Int) : ReviewAction
    data object DismissMessage : ReviewAction
}

/**
 * Reviewing and cropping a document's pages.
 *
 * The crop is committed in two places, and both matter: when the user moves to another page, and when
 * they leave the screen. Committing only on "done" would lose a crop if the process died, and
 * committing on every drag frame would write a recipe file per touch event.
 *
 * ## Injected, with two assisted parameters (1.1-19 step 5)
 *
 * A review session is identified by *which* page of *which* document the user opened — both are route
 * arguments, and no graph can supply either — so they are `@Assisted` and travel in `CreationExtras`. The
 * repository and the renderer come from the graph. The parts are `@AssistedInject` + `@Assisted`, an
 * `@AssistedFactory` that reads the values back out, and `@ContributesIntoMap` so the factory itself is
 * discoverable; `DocumentViewModel` carries the same pattern with one argument instead of two.
 *
 * `@Assisted` parameters match **by name** (Metro's MEEP-1826), so the names here and in `create` must
 * stay in step — a rename on one side is a compile error rather than a silent runtime failure.
 */
@AssistedInject
class ReviewViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted private val startPageId: PageId?,
    private val repository: DocumentRepository,
    private val renderer: PageRenderer,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ReviewViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ReviewViewModel = create(
            documentId = extras.get(DOCUMENT_ID) ?: error("ReviewViewModel needs $DOCUMENT_ID"),
            startPageId = extras.get(START_PAGE_ID),
        )

        fun create(@Assisted documentId: DocumentId, @Assisted startPageId: PageId?): ReviewViewModel
    }

    /**
     * The route arguments' keys, in the companion that also holds the class's own constants.
     *
     * `START_PAGE_ID` is `Key<PageId>` and **not** `Key<PageId?>`: a `CreationExtras` slot holds a non-null
     * value, so "no start page" is expressed by *not setting the key* rather than by setting it to null.
     * The factory reads it with a plain `extras.get`, which returns null for an absent key — so the
     * ViewModel's nullable parameter means the same thing either way, and there is no sentinel to get
     * wrong.
     */
    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        val START_PAGE_ID: CreationExtras.Key<PageId> = object : CreationExtras.Key<PageId> {}

        /** Each tap of "include more" grows the crop by this fraction of the page. */
        const val EXPAND_STEP = 0.02f
    }

    private val state = MutableStateFlow(ReviewUiState())
    val uiState: StateFlow<ReviewUiState> = state.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val document = repository.document(documentId)
        val pages = repository.pages(documentId)
        val startIndex = startPageId?.let { id -> pages.indexOfFirst { it.id == id } } ?: 0
        val index = if (startIndex >= 0) startIndex else 0
        state.value = state.value.copy(
            loading = false,
            documentId = documentId,
            pages = pages,
            currentIndex = index,
        )
        applyPage(pages.getOrNull(index), render = false)
    }

    fun onAction(action: ReviewAction) {
        // Every entry is braced because most of them need a block; see `CameraViewModel.onAction` for
        // why the consistency is worth having.
        when (action) {
            is ReviewAction.SelectPage -> {
                viewModelScope.launch {
                    commitCrop()
                    commitAppearance()
                    state.value = state.value.copy(currentIndex = action.index)
                    applyPage(state.value.currentPage, render = true)
                }
            }

            is ReviewAction.SetQuad -> {
                state.value = state.value.copy(quad = action.quad)
            }

            ReviewAction.ResetCrop -> {
                state.value = state.value.copy(quad = Quad.FULL)
            }

            is ReviewAction.SetFilter -> {
                state.value = state.value.copy(filter = state.value.filter.copy(id = action.filterId))
            }

            is ReviewAction.SetAdjustments -> {
                state.value = state.value.copy(adjustments = action.adjustments)
            }

            ReviewAction.Render -> {
                viewModelScope.launch {
                    commitAppearance()
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.ExpandCrop -> {
                state.value = state.value.copy(
                    quad = CropEditor.expand(state.value.quad, EXPAND_STEP),
                )
            }

            ReviewAction.RotateClockwise -> {
                viewModelScope.launch {
                    val page = state.value.currentPage ?: return@launch
                    // Rotation lives in the recipe, not in the file, so it is free and reversible.
                    val rotated = page.recipe.copy(rotation = (page.recipe.rotation + 90) % 360)
                    persist(page.recipe.copy(quad = state.value.quad), rotated)
                    applyPage(state.value.currentPage?.copy(recipe = rotated), render = true)
                }
            }

            ReviewAction.CommitCrop -> {
                viewModelScope.launch {
                    commitCrop()
                    applyPage(state.value.currentPage, render = true)
                }
            }

            ReviewAction.DeleteCurrent -> {
                viewModelScope.launch { deleteCurrent() }
            }

            is ReviewAction.MoveCurrent -> {
                viewModelScope.launch { moveCurrent(action.direction) }
            }

            ReviewAction.DismissMessage -> {
                state.value = state.value.copy(messageKey = null)
            }
        }
    }

    /**
     * Writes the filter and the adjustments into the page's recipe.
     *
     * Separate from [commitCrop] because the two are committed at different moments: the crop is
     * committed when the user lets go of a handle and moves on, and the appearance when they ask for the
     * page to be re-rendered - a slider drag emits a value per frame, and writing a recipe file per frame
     * would be a hundred writes for one gesture.
     */
    private suspend fun commitAppearance() {
        val page = state.value.currentPage ?: return
        val next = page.recipe.copy(
            filter = state.value.filter,
            adjust = state.value.adjustments,
        )
        if (page.recipe.filter == next.filter && page.recipe.adjust == next.adjust) return
        persist(page.recipe, next)
    }

    /** Writes the crop into the page's recipe if it actually changed. */
    private suspend fun commitCrop() {
        val page = state.value.currentPage ?: return
        val quad = state.value.quad
        if (page.recipe.quad == quad) return
        persist(page.recipe.copy(quad = quad), page.recipe.copy(quad = quad))
    }

    private suspend fun persist(previous: app.openscanner.core.model.Recipe, next: app.openscanner.core.model.Recipe) {
        if (previous == next) return
        val result = repository.updateRecipe(state.value.currentPage?.id ?: return, next)
        if (result.errorOrNull() != null) {
            state.value = state.value.copy(messageKey = "error_recipe_write")
            return
        }
        // The cached render for the old recipe is now stale; the renderer's key handles that, but the
        // page list has to be refreshed so the next action reads the new recipe.
        state.value = state.value.copy(
            pages = state.value.pages.mapIndexed { index, page ->
                if (index == state.value.currentIndex) page.copy(recipe = next) else page
            },
        )
    }

    /**
     * Points the editor at a page.
     *
     * While cropping, the editor draws the *original*: cropping a render would compound one crop on top
     * of another, and the user would be adjusting something they already adjusted.
     */
    private suspend fun applyPage(page: Page?, render: Boolean) {
        if (page == null) {
            state.value = state.value.copy(imagePath = null, quad = Quad.FULL)
            return
        }
        state.value = state.value.copy(
            quad = page.recipe.quad ?: Quad.FULL,
            filter = page.recipe.filter,
            adjustments = page.recipe.adjust,
            imagePath = page.originalPath,
            imageWidth = page.width,
            imageHeight = page.height,
        )
        if (render) {
            state.value = state.value.copy(rendering = true)
            val rendered = renderer.render(page)
            state.value = if (rendered.isSuccess) {
                val value = rendered.getOrNull()
                state.value.copy(
                    rendering = false,
                    imagePath = value?.path ?: page.originalPath,
                    imageWidth = value?.widthPx?.takeIf { it > 0 } ?: page.width,
                    imageHeight = value?.heightPx?.takeIf { it > 0 } ?: page.height,
                )
            } else {
                state.value.copy(rendering = false, messageKey = "error_render_failed")
            }
        }
    }

    private suspend fun deleteCurrent() {
        val page = state.value.currentPage ?: return
        val result = repository.deletePage(page.id)
        if (result.errorOrNull() != null) {
            state.value = state.value.copy(messageKey = "error_delete_failed")
            return
        }
        val remaining = state.value.pages.filterNot { it.id == page.id }
        val index = state.value.currentIndex.coerceAtMost((remaining.size - 1).coerceAtLeast(0))
        state.value = state.value.copy(pages = remaining, currentIndex = index, messageKey = null)
        applyPage(remaining.getOrNull(index), render = false)
    }

    private suspend fun moveCurrent(direction: Int) {
        val pages = state.value.pages.toMutableList()
        val from = state.value.currentIndex
        val to = from + direction
        if (to < 0 || to >= pages.size) return
        val moved = pages.removeAt(from)
        pages.add(to, moved)
        val result = repository.reorderPages(documentId, pages.map { it.id })
        if (result.errorOrNull() != null) {
            state.value = state.value.copy(messageKey = "error_reorder_failed")
            return
        }
        state.value = state.value.copy(pages = pages, currentIndex = to)
    }

    /** Commits on the way out, so a crop is never lost to a back press. */
    fun commitAndExit(onDone: () -> Unit) {
        viewModelScope.launch {
            commitCrop()
            commitAppearance()
            onDone()
        }
    }
}

/** The result of a repository write, reduced to "did it fail" for the screen's message. */
internal val <T> OsResult<T>.failed: Boolean get() = errorOrNull() != null
