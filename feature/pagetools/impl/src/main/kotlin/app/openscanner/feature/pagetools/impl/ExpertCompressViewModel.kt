// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfImageTarget
import app.openscanner.engine.pdf.PdfReadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

/**
 * One image of the document as the expert panel lists it (FR-PDF-020): where it is, how many pixels it has, the size it is drawn at,
 * the resolution that gives on the page ([dpi], null when the page does not draw it directly), and the target the person set. An image
 * the person has not touched ([touched] false) keeps its own bytes; only a touched one is written at its target.
 */
data class ExpertImageRow(
    val key: String,
    val pageIndex: Int,
    val resourceName: String,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val displayWidthPt: Float,
    val displayHeightPt: Float,
    val dpi: Float?,
    val storedBytes: Long,
    val targetDpi: Int,
    val quality: Int,
    val touched: Boolean,
)

/**
 * What the expert compression panel shows. [predictedBytes] is the size the current settings would write, measured by the writer
 * before anything is changed; [applied] is true once the file has been compressed in place.
 */
data class ExpertCompressUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val originalBytes: Long = 0L,
    val rows: List<ExpertImageRow> = emptyList(),
    val subsetFonts: Boolean = false,
    val objectStreams: Boolean = false,
    val dropThumbnails: Boolean = false,
    val predictedBytes: Long? = null,
    val predicting: Boolean = false,
    val busy: Boolean = false,
    val applied: Boolean = false,
    val errorKey: String? = null,
    /**
     * The version "Compress in place" kept of the original, which the snackbar's Undo restores (Milestone R D4); null before an
     * apply or when none was kept. [undoToken] changes with each apply, so each is offered once.
     */
    val undoVersionId: String? = null,
    val undoToken: Long = 0L,
    /** The file is password-protected, so it cannot be changed in place without losing its password. */
    val encrypted: Boolean = false,
    /** The size the file has after "Compress in place", shown beside the size it had before. */
    val appliedBytes: Long? = null,
    /** How far the running measurement or in-place write has got, counted as it goes (R10b-011); 0 of 0 before it has counted. */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
)

sealed interface ExpertCompressAction {
    data class Unlock(val password: String) : ExpertCompressAction

    /** Sets the target resolution and JPEG quality of one image, by its [ExpertImageRow.key]. The target is kept as typed until it is used. */
    data class SetImage(val key: String, val targetDpi: Int, val quality: Int) : ExpertCompressAction

    /** Puts one image back to its own bytes. */
    data class KeepImage(val key: String) : ExpertCompressAction

    data class SetSubsetFonts(val on: Boolean) : ExpertCompressAction

    data class SetObjectStreams(val on: Boolean) : ExpertCompressAction

    data class SetDropThumbnails(val on: Boolean) : ExpertCompressAction

    /** Measures the size the current settings would write. */
    data object Preview : ExpertCompressAction

    /** Compresses the file in place, after a version snapshot. */
    data object Apply : ExpertCompressAction

    data object DismissMessage : ExpertCompressAction

    /** Stops the measurement or the in-place write that is running; the file is left as it was (R10b-011). */
    data object Stop : ExpertCompressAction
}

/**
 * The expert compression panel for one PDF document (FR-PDF-020): each image's resolution and quality, the font, object-stream and
 * thumbnail switches, a size preview, and the in-place write. The page-level compress screen writes a copy as a new document; this
 * panel changes the file itself, and only after the file is snapshotted as a version.
 */
@AssistedInject
class ExpertCompressViewModel(
    @Assisted private val documentId: DocumentId,
    private val tools: PdfToolApi,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ExpertCompressViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ExpertCompressViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("ExpertCompressViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): ExpertCompressViewModel
    }

    private val screen = MutableStateFlow(ExpertCompressUiState())
    val state: StateFlow<ExpertCompressUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null

    /** The measurement running now, so Stop can cancel it. */
    private var measuring: Job? = null

    /** The in-place write running now, so Stop can cancel it; the copy is written beside the file, so a stop leaves the file as it was. */
    private var writing: Job? = null

    init {
        open(password = null)
    }

    fun onAction(action: ExpertCompressAction) {
        when (action) {
            is ExpertCompressAction.Unlock -> open(action.password)
            is ExpertCompressAction.SetImage -> setImage(action.key, action.targetDpi, action.quality)
            is ExpertCompressAction.KeepImage -> keepImage(action.key)
            is ExpertCompressAction.SetSubsetFonts -> changed { it.copy(subsetFonts = action.on) }
            is ExpertCompressAction.SetObjectStreams -> changed { it.copy(objectStreams = action.on) }
            is ExpertCompressAction.SetDropThumbnails -> changed { it.copy(dropThumbnails = action.on) }
            ExpertCompressAction.Preview -> preview()
            ExpertCompressAction.Apply -> compressInPlace()
            ExpertCompressAction.DismissMessage -> screen.update { it.copy(errorKey = null) }
            ExpertCompressAction.Stop -> stop()
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("ExpertCompressViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    val original = tools.document(documentId)?.sizeBytes ?: 0L
                    when (val images = tools.images(documentId, password)) {
                        is PdfReadResult.Read -> screen.update {
                            it.copy(
                                title = result.opened.title,
                                status = OrganizeStatus.READY,
                                originalBytes = original,
                                rows = images.value.map(::rowOf),
                                encrypted = result.opened.info.encrypted,
                            )
                        }

                        is PdfReadResult.Unreadable -> screen.update {
                            it.copy(title = result.opened.title, status = OrganizeStatus.FAILED, errorKey = images.reasonKey)
                        }

                        PdfReadResult.PasswordRequired -> screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }

                        PdfReadResult.WrongPassword -> screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                    }
                }

                OpenState.PasswordRequired -> {
                    screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }
                }

                OpenState.WrongPassword -> {
                    screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                }

                is OpenState.Failed -> {
                    screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = result.reasonKey) }
                }
            }
        }
    }

    private fun setImage(key: String, targetDpi: Int, quality: Int) {
        changed { state ->
            state.copy(
                rows = state.rows.map {
                    if (it.key ==
                        key
                    )
                        it.copy(targetDpi = targetDpi, quality = quality, touched = true)
                    else
                        it
                },
            )
        }
    }

    private fun keepImage(key: String) {
        changed { state ->
            state.copy(rows = state.rows.map { if (it.key == key) it.copy(touched = false) else it })
        }
    }

    /** A setting changed: the size predicted for the old one no longer holds, so it is cleared until the next preview. */
    private fun changed(change: (ExpertCompressUiState) -> ExpertCompressUiState) {
        screen.update { change(it).copy(predictedBytes = null, errorKey = null) }
    }

    private fun preview() {
        val document = opened ?: return
        val current = screen.value
        if (current.busy || current.predicting || current.status != OrganizeStatus.READY) return
        val setting = compressionOf(current)
        screen.update { it.copy(predicting = true, errorKey = null, progressDone = 0, progressTotal = 0) }
        measuring = viewModelScope.launchSafely("ExpertCompressViewModel.preview") {
            val result = tools.predictCompression(documentId, document.password, document.info, setting) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            // A measurement of settings the person has since changed is not shown: the size would be for other settings.
            result.onSuccess { bytes ->
                screen.update {
                    val still = compressionOf(it) == setting
                    it.copy(
                        predicting = false,
                        predictedBytes = if (still) bytes else it.predictedBytes,
                        progressDone = 0,
                        progressTotal = 0,
                    )
                }
            }.onFailure { error ->
                screen.update { it.copy(predicting = false, errorKey = error.messageKey, progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private fun compressInPlace() {
        val document = opened ?: return
        val current = screen.value
        if (current.busy || current.predicting || current.status != OrganizeStatus.READY || current.applied) return
        screen.update { it.copy(busy = true, errorKey = null, progressDone = 0, progressTotal = 0) }
        writing = viewModelScope.launchSafely("ExpertCompressViewModel.compressInPlace") {
            val result = tools.compressInPlace(documentId, document.password, document.info, compressionOf(screen.value)) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            result.onSuccess {
                val size = tools.document(documentId)?.sizeBytes ?: current.originalBytes
                // The snapshot the write took is the newest version now: the Undo puts it back (Y1, D4).
                val kept = tools.newestVersionId(documentId)
                screen.update {
                    it.copy(
                        busy = false,
                        applied = true,
                        // The size the file had before is kept as it was; the size it has now is its own figure.
                        appliedBytes = size,
                        predictedBytes = null,
                        undoVersionId = kept,
                        undoToken = it.undoToken + 1,
                        progressDone = 0,
                        progressTotal = 0,
                    )
                }
            }.onFailure { error ->
                screen.update { it.copy(busy = false, errorKey = error.messageKey, progressDone = 0, progressTotal = 0) }
            }
        }
    }

    /**
     * Stops the in-place write or the measurement that is running. The write makes its copy beside the file and replaces the file only
     * when the copy is whole, so a stop leaves the file as it was, and the panel says so.
     */
    private fun stop() {
        val current = screen.value
        val job = (if (current.busy) writing else null) ?: (if (current.predicting) measuring else null) ?: return
        job.cancel()
        screen.update {
            it.copy(busy = false, predicting = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED)
        }
    }

    /**
     * The snackbar's Undo after "Compress in place": the original comes back from Versions. A plain suspend call, so it works
     * after the panel has closed; Versions keeps the compressed file too, as the restore's own snapshot.
     */
    suspend fun undoApply(versionId: String): Boolean {
        val restored = tools.restoreVersion(documentId, versionId).isSuccess
        // The file is the original again, so the settings unlock and the panel offers to compress once more, as it did before the apply.
        if (restored) screen.update { it.copy(applied = false, appliedBytes = null, predictedBytes = null) }
        return restored
    }

    /** The Undo has been offered; it is not offered again when the panel is shown again. */
    fun undoOffered() {
        screen.update { it.copy(undoVersionId = null) }
    }

    companion object {
        /** The resolution a new row starts at when the image has no displayed size: a common scan resolution. */
        const val DEFAULT_DPI: Int = 150

        /** The JPEG quality a new row starts at, the middle of the presets the compress screen offers. */
        const val DEFAULT_QUALITY: Int = 75

        /** The row key of an image: its page and resource name, unique within the document. */
        fun keyOf(pageIndex: Int, resourceName: String): String = "$pageIndex/$resourceName"

        /** One image as a row, starting at its own resolution (or [DEFAULT_DPI] when it has no displayed size) and untouched. */
        fun rowOf(image: PdfImageInfo): ExpertImageRow {
            val own = image.dpi?.roundToInt() ?: DEFAULT_DPI
            return ExpertImageRow(
                key = keyOf(image.pageIndex, image.resourceName),
                pageIndex = image.pageIndex,
                resourceName = image.resourceName,
                pixelWidth = image.pixelWidth,
                pixelHeight = image.pixelHeight,
                displayWidthPt = image.displayWidthPt,
                displayHeightPt = image.displayHeightPt,
                dpi = image.dpi,
                storedBytes = image.storedBytes,
                targetDpi = own.coerceIn(PdfCompression.MIN_DPI, PdfCompression.MAX_DPI),
                quality = DEFAULT_QUALITY,
                touched = false,
            )
        }

        /**
         * The setting the panel writes. The file-wide resolution and quality are the widest the writer allows, so no image is
         * downsampled or re-encoded beyond what its own target asks for; a re-encode is kept only where it makes the image smaller.
         * Only touched images carry a target. Targets and quality are clamped to the range the writer accepts.
         */
        fun compressionOf(state: ExpertCompressUiState): PdfCompression = PdfCompression(
            maxDpi = PdfCompression.MAX_DPI,
            jpegQuality = PdfCompression.MAX_QUALITY,
            imageTargets = state.rows.filter { it.touched }.map { row ->
                PdfImageTarget(
                    pageIndex = row.pageIndex,
                    resourceName = row.resourceName,
                    maxDpi = row.targetDpi.coerceIn(PdfCompression.MIN_DPI, PdfCompression.MAX_DPI),
                    jpegQuality = row.quality.coerceIn(PdfCompression.MIN_QUALITY, PdfCompression.MAX_QUALITY),
                    displayWidthPt = row.displayWidthPt,
                    displayHeightPt = row.displayHeightPt,
                )
            },
            subsetFonts = state.subsetFonts,
            objectStreams = state.objectStreams,
            dropThumbnails = state.dropThumbnails,
        )
    }
}
