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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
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

    /** The person stopped the work before its file was written, so nothing is left to show and the file the save made is removed. */
    data object Cancelled : ConvertPhase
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
    /** The picture the person took out last, which [ImagesToPdfAction.UndoRemove] puts back until the undo window closes (A5b-022). */
    val removed: RemovedPicture? = null,
)

/** A picture taken out of the plan, and the place it had. */
data class RemovedPicture(val index: Int, val image: ImageSource)

/** How long a removed picture can be put back, in milliseconds: the time the undo is offered for (A5b-022). */
private const val UNDO_WINDOW_MS = 6_000L

/** Everything the Images to PDF screen can ask for. */
sealed interface ImagesToPdfAction {
    data class Picked(val uris: List<Uri>) : ImagesToPdfAction

    /** [step] is -1 to move a picture earlier and 1 to move it later. */
    data class Move(val index: Int, val step: Int) : ImagesToPdfAction

    data class Remove(val index: Int) : ImagesToPdfAction

    /** Puts back the picture removed last, while the undo offered for it is still there (A5b-022). */
    data object UndoRemove : ImagesToPdfAction

    data class SetPageSize(val size: ImagePageSize) : ImagesToPdfAction

    data class SetOrientation(val orientation: PageOrientation) : ImagesToPdfAction

    data class SetMargin(val margin: PageMargin) : ImagesToPdfAction

    data class SetQuality(val quality: Int) : ImagesToPdfAction

    data object Create : ImagesToPdfAction

    /** Stops the PDF being made: nothing is added to the library, and the pictures stay chosen so it can be made again. */
    data object Stop : ImagesToPdfAction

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

                ImagesToPdfAction.UndoRemove -> undoRemove()

                is ImagesToPdfAction.SetPageSize -> options { it.copy(pageSize = action.size) }

                is ImagesToPdfAction.SetOrientation -> options { it.copy(orientation = action.orientation) }

                is ImagesToPdfAction.SetMargin -> options { it.copy(margin = action.margin) }

                is ImagesToPdfAction.SetQuality -> options { it.copy(quality = action.quality) }

                ImagesToPdfAction.Create -> create()

                ImagesToPdfAction.Stop -> stop()

                // A finished PDF took its pictures with it (their copies were deleted once it was queued), so the plan starts empty
                // again rather than listing pictures whose files are gone, which a second "Make PDF" would then skip as unreadable.
                ImagesToPdfAction.Reset -> state.update {
                    val plan = if (it.phase == ConvertPhase.Done) it.plan.copy(images = emptyList()) else it.plan
                    it.copy(plan = plan, phase = ConvertPhase.Choosing, skipped = 0)
                }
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

        /**
         * Takes a picture out of the plan. Its copy is kept for [UNDO_WINDOW_MS], so the removal can be undone (A5b-022), and is deleted when the
         * window closes. A removal made while another is undoable ends that one's window, so its copy is deleted at once.
         */
        private fun remove(index: Int) {
            val gone = state.value.plan.images.getOrNull(index) ?: return
            val earlier = state.value.removed
            edit { it.removed(index) }
            state.update { it.copy(removed = RemovedPicture(index, gone)) }
            viewModelScope.launch(dispatchers.io) {
                earlier?.image?.file?.delete()
                delay(UNDO_WINDOW_MS)
                // Still removed when the window closes: the copy goes. A picture put back by an undo is no longer the removed one.
                if (state.value.removed?.image === gone) {
                    state.update { it.copy(removed = null) }
                    gone.file.delete()
                }
            }
        }

        /** Puts back the picture removed last, where it was, while its undo window is open. */
        private fun undoRemove() {
            val removed = state.value.removed ?: return
            state.update { current ->
                current.copy(plan = current.plan.restored(removed.index, removed.image), removed = null)
            }
        }

        /** The PDF being made, so [ImagesToPdfAction.Stop] can stop it. */
        private var work: Job? = null

        private fun create() {
            val current = state.value
            if (!current.plan.canCreate || current.phase == ConvertPhase.Working) return
            val plan = current.plan
            val title = plan.titleAt(now())
            state.update { it.copy(phase = ConvertPhase.Working, skipped = 0, pagesDone = 0, pagesTotal = plan.images.size) }
            work = viewModelScope.launch {
                val pdf = workspace.newFile("pdf")
                try {
                    val made = converter.build(plan.images, plan.options, title, pdf) { done, total ->
                        state.update { it.copy(pagesDone = done, pagesTotal = total) }
                    }
                    // From here the PDF is the library's: a stop that arrives now must not take the file from under the queued import.
                    withContext(NonCancellable) {
                        val queued = queue.enqueue(
                            ImportRequest(
                                files = listOf(StagedFile(File(made.path), "$title.pdf")),
                                title = title,
                            ),
                        )
                        if (queued == null) {
                            // Nothing will ever read the PDF now, so its copy in the workspace is removed rather than left behind.
                            withContext(dispatchers.io) { File(made.path).delete() }
                            state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.QUEUE_FAILED)) }
                        } else {
                            withContext(dispatchers.io) { plan.images.forEach { it.file.delete() } }
                            state.update { it.copy(phase = ConvertPhase.Done, skipped = made.skipped.size) }
                        }
                    }
                } catch (failure: ConversionException) {
                    // A PDF half made before the failure is removed from the workspace, as it is for a stop: nothing reads it again.
                    withContext(NonCancellable + dispatchers.io) { pdf.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    // Stopped (or the screen closed) before the PDF was queued: the half-made file is removed, and the pictures stay.
                    withContext(NonCancellable + dispatchers.io) { pdf.delete() }
                    state.update { if (it.phase == ConvertPhase.Working) it.copy(phase = ConvertPhase.Cancelled) else it }
                    throw cancelled
                } catch (memory: OutOfMemoryError) {
                    withContext(NonCancellable + dispatchers.io) { pdf.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.ARCHIVE_TOO_LARGE)) }
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    withContext(NonCancellable + dispatchers.io) { pdf.delete() }
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                }
            }
        }

        /** Stops the PDF being made, if one is; the pictures stay in the plan. */
        private fun stop() {
            if (state.value.phase != ConvertPhase.Working) return
            work?.cancel()
        }

        /**
         * The screen is gone for good: the copies of the pictures still in the plan, or waiting for an undo, are deleted, since nothing will
         * read them now. A PDF already queued has its own file in the workspace and does not need them.
         */
        override fun onCleared() {
            val left = state.value.plan.images.map { it.file } + listOfNotNull(state.value.removed?.image?.file)
            left.forEach { it.delete() }
        }
    }
