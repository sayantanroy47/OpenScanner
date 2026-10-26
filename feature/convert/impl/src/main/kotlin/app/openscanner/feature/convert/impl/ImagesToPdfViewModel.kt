// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImageSource
import app.openscanner.core.domain.convert.ImagesToPdf
import app.openscanner.core.domain.convert.ImagesToPdfOptions
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where a conversion stands. The screens show one sentence or one progress line for each. */
sealed interface ConvertPhase {
    data object Choosing : ConvertPhase

    data object Working : ConvertPhase

    /** The work is finished: the PDF was queued for the library, or the pages were saved. */
    data object Done : ConvertPhase

    data class Failed(val failure: ConversionFailure) : ConvertPhase
}

/** What the Images to PDF screen shows. */
data class ImagesToPdfUiState(
    val plan: ImagesToPdfPlan = ImagesToPdfPlan(),
    val phase: ConvertPhase = ConvertPhase.Choosing,
    /** How many pictures the finished PDF left out because they could not be read. */
    val skipped: Int = 0,
    /** Pages made so far while the PDF is being made, out of [pagesTotal]; both 0 until the job reports. */
    val pagesDone: Int = 0,
    val pagesTotal: Int = 0,
)

/** Everything the Images to PDF screen can ask for. */
sealed interface ImagesToPdfAction {
    data class Picked(val uris: List<Uri>) : ImagesToPdfAction

    /** [step] is -1 to move a picture earlier and 1 to move it later. */
    data class Move(val index: Int, val step: Int) : ImagesToPdfAction

    data class Remove(val index: Int) : ImagesToPdfAction

    data class SetPageSize(val size: ImagePageSize) : ImagesToPdfAction

    data class SetOrientation(val orientation: PageOrientation) : ImagesToPdfAction

    data class SetMargin(val margin: PageMargin) : ImagesToPdfAction

    data class SetQuality(val quality: Int) : ImagesToPdfAction

    data object Create : ImagesToPdfAction

    /** Back to choosing, after a failure or a finished PDF. */
    data object Reset : ImagesToPdfAction
}

/**
 * The Images to PDF tool (FR-CNV-001): pictures in, one PDF added to the library.
 *
 * The pictures are copied when they are picked, made into a PDF on a background dispatcher, and the PDF is queued as an
 * import so the library gets it the same way it gets any PDF the person imports. Nothing here navigates or touches the
 * screen; the screen reads [uiState] and sends [ImagesToPdfAction]s.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ImagesToPdfViewModel
    @Inject
    constructor(
        private val picks: PickedFiles,
        private val converter: ImagesToPdf,
        private val workspace: ConversionWorkspace,
        private val queue: ImportQueue,
        private val dispatchers: AppDispatchers,
    ) : ViewModel() {
        private val state = MutableStateFlow(ImagesToPdfUiState())

        val uiState: StateFlow<ImagesToPdfUiState> = state.asStateFlow()

        /** The clock the document's title is read from. A test sets it to a fixed time. */
        internal var now: () -> Long = System::currentTimeMillis

        fun onAction(action: ImagesToPdfAction) {
            when (action) {
                is ImagesToPdfAction.Picked -> pick(action.uris)
                is ImagesToPdfAction.Move -> edit { it.moved(action.index, action.step) }
                is ImagesToPdfAction.Remove -> remove(action.index)
                is ImagesToPdfAction.SetPageSize -> options { it.copy(pageSize = action.size) }
                is ImagesToPdfAction.SetOrientation -> options { it.copy(orientation = action.orientation) }
                is ImagesToPdfAction.SetMargin -> options { it.copy(margin = action.margin) }
                is ImagesToPdfAction.SetQuality -> options { it.copy(quality = action.quality) }
                ImagesToPdfAction.Create -> create()
                ImagesToPdfAction.Reset -> state.update { it.copy(phase = ConvertPhase.Choosing, skipped = 0) }
            }
        }

        private fun edit(change: (ImagesToPdfPlan) -> ImagesToPdfPlan) {
            state.update { it.copy(plan = change(it.plan)) }
        }

        private fun options(change: (ImagesToPdfOptions) -> ImagesToPdfOptions) {
            edit { it.copy(options = change(it.options)) }
        }

        private fun pick(uris: List<Uri>) {
            if (uris.isEmpty()) return
            viewModelScope.launch {
                val staged = picks.copy(uris).map { ImageSource(it.file, it.displayName) }
                edit { it.added(staged) }
            }
        }

        /** Takes a picture out of the plan and deletes its copy, which only this screen ever made. */
        private fun remove(index: Int) {
            val gone = state.value.plan.images.getOrNull(index)
            edit { it.removed(index) }
            if (gone != null) {
                viewModelScope.launch(dispatchers.io) { gone.file.delete() }
            }
        }

        private fun create() {
            val current = state.value
            if (!current.plan.canCreate || current.phase == ConvertPhase.Working) return
            val plan = current.plan
            val title = plan.titleAt(now())
            state.update { it.copy(phase = ConvertPhase.Working, skipped = 0, pagesDone = 0, pagesTotal = plan.images.size) }
            viewModelScope.launch {
                try {
                    val pdf = workspace.newFile("pdf")
                    val made = converter.build(plan.images, plan.options, title, pdf) { done, total ->
                        state.update { it.copy(pagesDone = done, pagesTotal = total) }
                    }
                    val queued = queue.enqueue(
                        ImportRequest(
                            files = listOf(StagedFile(File(made.path), "$title.pdf")),
                            title = title,
                        ),
                    )
                    if (queued == null) {
                        state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.QUEUE_FAILED)) }
                        return@launch
                    }
                    withContext(dispatchers.io) { plan.images.forEach { it.file.delete() } }
                    state.update { it.copy(phase = ConvertPhase.Done, skipped = made.skipped.size) }
                } catch (failure: ConversionException) {
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                }
            }
        }
    }
