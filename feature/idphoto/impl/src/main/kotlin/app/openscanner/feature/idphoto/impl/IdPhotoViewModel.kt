// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.idphoto.BackgroundChoice
import app.openscanner.core.domain.idphoto.BackgroundReplacer
import app.openscanner.core.domain.idphoto.CropRect
import app.openscanner.core.domain.idphoto.FacePlacement
import app.openscanner.core.domain.idphoto.Framing
import app.openscanner.core.domain.idphoto.IdPhotoGeometry
import app.openscanner.core.domain.idphoto.IdPhotoMaker
import app.openscanner.core.domain.idphoto.PrintSheet
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.core.presets.IdPhotoPresets
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** Which half of the job the screen is showing. */
enum class IdPhotoStep { FRAME, RESULT }

/** What goes behind the head: the preset's own colour, a choice of the common ones, or what was photographed. */
enum class BackgroundOption(val rgb: Int?) {
    PRESET(null),
    WHITE(0xFFFFFF),
    LIGHT_GREY(0xE6E6E6),
    LIGHT_BLUE(0xBFD9F2),
    KEEP(null),
}

/** The print sheet to make, or none. */
enum class SheetOption(val sheet: PrintSheet.Sheet?) {
    NONE(null),
    FOUR_BY_SIX(PrintSheet.Sheet.FOUR_BY_SIX),
    FIVE_BY_SEVEN(PrintSheet.Sheet.FIVE_BY_SEVEN),
    A4(PrintSheet.Sheet.A4),
    LETTER(PrintSheet.Sheet.LETTER),
}

/** What a run made, as the screen shows it. */
data class IdPhotoOutcome(
    val photoPath: String,
    val sheetPath: String?,
    val widthPx: Int,
    val heightPx: Int,
    val kilobytes: Int,
    val fits: Boolean,
    val belowMinimum: Boolean,
    val copies: Int,
    val backgroundReplaced: Boolean,
    val backgroundFailure: BackgroundReplacer.Failure?,
)

/** Something to say once: what could not be done, or what was done. */
enum class IdPhotoMessage {
    COULD_NOT_READ,
    COULD_NOT_MAKE,
    SAVED,
    COULD_NOT_SAVE,

    /** No face was found in the picture: the frame is left where it is, to be set by hand (A12c-315). */
    NO_FACE,

    /** More than one face: the frame is left by hand, since it is not known which head is the person's (A12c-315). */
    SEVERAL_FACES,

    /** The face finder could not run, so nothing was looked for; the frame is left by hand. */
    FACES_UNAVAILABLE,
}

data class IdPhotoUiState(
    val loading: Boolean = true,
    val presets: List<IdPhotoPreset> = IdPhotoPresets.all,
    val presetId: String? = IdPhotoPresets.all.firstOrNull()?.id,
    /** A JPEG of the picture to frame, for the screen to show. */
    val sourcePath: String? = null,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val zoom: Float = DEFAULT_ZOOM,
    val centreX: Float = DEFAULT_CENTRE_X,
    val centreY: Float = DEFAULT_CENTRE_Y,
    val background: BackgroundOption = BackgroundOption.PRESET,
    val sheet: SheetOption = SheetOption.FOUR_BY_SIX,
    val step: IdPhotoStep = IdPhotoStep.FRAME,
    val working: Boolean = false,
    val outcome: IdPhotoOutcome? = null,
    val savedDocument: DocumentId? = null,
    val message: IdPhotoMessage? = null,
) {
    val preset: IdPhotoPreset? get() = presets.firstOrNull { it.id == presetId }

    /** The frame as the person has set it, in the picture's pixels; null until the picture is loaded. */
    val crop: CropRect?
        get() {
            val preset = preset ?: return null
            if (sourceWidth <= 0 || sourceHeight <= 0) return null
            return IdPhotoGeometry.cropFor(sourceWidth, sourceHeight, preset, zoom, centreX, centreY)
        }

    companion object {
        const val DEFAULT_ZOOM = 2f
        const val DEFAULT_CENTRE_X = 0.5f
        const val DEFAULT_CENTRE_Y = 0.42f
    }
}

sealed interface IdPhotoAction {
    data class SelectPreset(val id: String) : IdPhotoAction

    /** Moves the frame by shares of the picture's width and height. */
    data class Move(val dx: Float, val dy: Float) : IdPhotoAction

    /** Scales the zoom by [factor]: above 1 the frame gets smaller, so the head gets bigger in it. */
    data class Zoom(val factor: Float) : IdPhotoAction

    data class SetBackground(val option: BackgroundOption) : IdPhotoAction

    data class SetSheet(val option: SheetOption) : IdPhotoAction

    data object Make : IdPhotoAction

    data object BackToFrame : IdPhotoAction

    /** Files the result as a document; [title] is already resolved from a string resource. */
    data class SaveToLibrary(val title: String) : IdPhotoAction

    data object MessageShown : IdPhotoAction
}

/**
 * The passport and ID photo screen's state (M1 1.20-02, FR-EDT-020).
 *
 * The person frames the head under a guide for the chosen preset - there is no face detector, so the guide is what makes the
 * head the right size - then **Make** cuts the frame, replaces the background, fits the file to the preset's kilobytes and lays
 * out the print sheet. Everything that touches pixels is [IdPhotoMaker]'s; this class only keeps the choices and the result.
 */
@AssistedInject
class IdPhotoViewModel(
    @Assisted private val documentId: DocumentId,
    @Assisted private val pageId: PageId,
    private val maker: IdPhotoMaker,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(IdPhotoViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): IdPhotoViewModel = create(
            documentId = extras.get(DOCUMENT_ID) ?: error("IdPhotoViewModel needs $DOCUMENT_ID"),
            pageId = extras.get(PAGE_ID) ?: error("IdPhotoViewModel needs $PAGE_ID"),
        )

        fun create(@Assisted documentId: DocumentId, @Assisted pageId: PageId): IdPhotoViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}
        val PAGE_ID: CreationExtras.Key<PageId> = object : CreationExtras.Key<PageId> {}
        private const val STEP_KILOBYTE = 1024f
    }

    private val state = MutableStateFlow(IdPhotoUiState())
    val uiState: StateFlow<IdPhotoUiState> = state

    private var source: app.openscanner.engine.imaging.PixelImage? = null
    private var made: IdPhotoMaker.Made? = null

    init {
        viewModelScope.launch {
            val loaded = guarded { maker.load(pageId).getOrNull() }
            if (loaded == null) {
                state.update { it.copy(loading = false, message = IdPhotoMessage.COULD_NOT_READ) }
            } else {
                source = loaded.image
                // One face is placed on open: its head on the preset's guide, and the frame the person can then move. Nothing else is
                // placed, and the person is told why (A12c-315).
                val preset = state.value.preset
                var framing: Framing? = null
                val notice = when (val faces = loaded.faces) {
                    null -> IdPhotoMessage.FACES_UNAVAILABLE
                    else -> when (FacePlacement.findingOf(faces)) {
                        FacePlacement.Finding.NONE -> IdPhotoMessage.NO_FACE
                        FacePlacement.Finding.SEVERAL -> IdPhotoMessage.SEVERAL_FACES
                        FacePlacement.Finding.ONE -> {
                            framing = preset?.let { p ->
                                FacePlacement.cropFor(p, faces.single())?.let { crop ->
                                    FacePlacement.framingOf(loaded.image.width, loaded.image.height, p, crop)
                                }
                            }
                            null
                        }
                    }
                }
                state.update {
                    it.copy(
                        loading = false,
                        sourcePath = loaded.displayPath,
                        sourceWidth = loaded.image.width,
                        sourceHeight = loaded.image.height,
                        zoom = framing?.zoom ?: it.zoom,
                        centreX = framing?.centreX ?: it.centreX,
                        centreY = framing?.centreY ?: it.centreY,
                        message = notice ?: it.message,
                    )
                }
            }
        }
    }

    fun onAction(action: IdPhotoAction) {
        when (action) {
            is IdPhotoAction.SelectPreset -> {
                state.update { if (it.presets.any { p -> p.id == action.id }) it.copy(presetId = action.id) else it }
            }

            is IdPhotoAction.Move -> {
                state.update {
                    it.copy(
                        centreX = (it.centreX + action.dx).coerceIn(0f, 1f),
                        centreY = (it.centreY + action.dy).coerceIn(0f, 1f),
                    )
                }
            }

            is IdPhotoAction.Zoom -> {
                state.update {
                    it.copy(
                        zoom = (it.zoom * action.factor).coerceIn(IdPhotoGeometry.MIN_ZOOM, IdPhotoGeometry.MAX_ZOOM),
                    )
                }
            }

            is IdPhotoAction.SetBackground -> {
                state.update { it.copy(background = action.option) }
            }

            is IdPhotoAction.SetSheet -> {
                state.update { it.copy(sheet = action.option) }
            }

            IdPhotoAction.Make -> {
                make()
            }

            IdPhotoAction.BackToFrame -> {
                state.update { it.copy(step = IdPhotoStep.FRAME) }
            }

            is IdPhotoAction.SaveToLibrary -> {
                save(action.title)
            }

            IdPhotoAction.MessageShown -> {
                state.update { it.copy(message = null) }
            }
        }
    }

    private fun make() {
        val image = source ?: return
        val current = state.value
        // A second tap while a run is in flight must not start another: two runs would write the same shared files at once.
        if (current.working) return
        val preset = current.preset ?: return
        val crop = current.crop ?: return
        val background = when (current.background) {
            BackgroundOption.KEEP -> BackgroundChoice.Keep
            BackgroundOption.PRESET -> BackgroundChoice.Colour(preset.backgroundRgb)
            else -> BackgroundChoice.Colour(current.background.rgb ?: preset.backgroundRgb)
        }
        state.update { it.copy(working = true) }
        viewModelScope.launch {
            val result = guarded { maker.make(image, crop, preset, background, current.sheet.sheet).getOrNull() }
            if (result == null) {
                state.update { it.copy(working = false, message = IdPhotoMessage.COULD_NOT_MAKE) }
                return@launch
            }
            made = result
            state.update {
                it.copy(
                    working = false,
                    step = IdPhotoStep.RESULT,
                    savedDocument = null,
                    outcome = IdPhotoOutcome(
                        photoPath = result.photoFile.absolutePath,
                        sheetPath = result.sheetFile?.absolutePath,
                        widthPx = result.photo.width,
                        heightPx = result.photo.height,
                        // Rounded up, as the form's limit is counted: a file over 240 KB by a few bytes reads 241, not 240.
                        kilobytes = ceil(result.photoJpeg.size / STEP_KILOBYTE).toInt().coerceAtLeast(1),
                        fits = result.fits,
                        belowMinimum = result.belowMinimum,
                        copies = result.copies,
                        backgroundReplaced = result.backgroundReplaced,
                        backgroundFailure = result.backgroundFailure,
                    ),
                )
            }
        }
    }

    private fun save(title: String) {
        val result = made ?: return
        // A second tap while the save runs, or after it has, must not file the picture twice.
        if (state.value.savedDocument != null || state.value.working) return
        state.update { it.copy(working = true) }
        viewModelScope.launch {
            val id = guarded { maker.saveToLibrary(result, title).getOrNull() }
            state.update {
                if (id != null) {
                    it.copy(working = false, savedDocument = id, message = IdPhotoMessage.SAVED)
                } else {
                    it.copy(working = false, message = IdPhotoMessage.COULD_NOT_SAVE)
                }
            }
        }
    }

    /**
     * [work]'s result, or null when it threw: a picture too big for memory or a fault in the maker must end the run with its
     * message and clear [IdPhotoUiState.working], not crash the app or leave Make greyed out for good. Leaving the screen still
     * cancels the run.
     */
    private suspend fun <T> guarded(work: suspend () -> T?): T? = try {
        work()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: Exception) {
        null
    }
}
