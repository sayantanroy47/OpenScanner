// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.export.SizeModel
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PaperPreset
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The share and save sheet's state (FR-SND-001).
 *
 * The estimate is the point of the sheet: "PDF, 12 pages, 4.2 MB" tells the user what they are about
 * to send before they send it, and it is the real artifact's size because the export is built rather
 * than predicted. The build is debounced, because a user sweeping a quality slider should not start
 * twelve exports.
 */
data class ShareUiState(
    val loading: Boolean = true,
    val document: Document? = null,
    val pageCount: Int = 0,
    val format: ExportFormat = ExportFormat.PDF,
    val rangeText: String = "",
    val range: PageRange = PageRange.All,
    val includeTextLayer: Boolean = true,
    val pageSize: PaperPreset = PaperPreset.AUTO,
    val artifact: ExportArtifact? = null,
    val estimating: Boolean = false,
    val messageKey: String? = null,
    val busy: Boolean = false,
    /**
     * A size ceiling the export must fit under, or null for "keep the quality" (M1 task 1.2-07).
     *
     * The board's row is `Original · Under 1 MB · Under 500 KB · Under 200 KB`, and `Original` — the default —
     * is **not** "no target" as a missing value but as a deliberate choice: it is the state the chips render as
     * selected, so storing it as null and rendering null as `Original` keeps the schema free of a sentinel.
     */
    val sizeTargetBytes: Long? = null,
    /** The built-in presets and the person's own (M1 1.11-09). */
    val presets: List<ExportPresets.Preset> = emptyList(),
    /** The preset the current settings came from, until one of them is changed by hand. */
    val selectedPresetId: String? = null,
    /** The JPEG quality, longest edge and bit depth; quality has its own slider under More options, the others come from a preset. */
    val quality: Int = ExportSpec.DEFAULT_QUALITY,
    val maxLongEdgePx: Int = ExportSpec.DEFAULT_MAX_LONG_EDGE,
    val oneBit: Boolean = false,
    /** The folder saves go into (a persisted tree URI), or null until the person has chosen one (M1 1.11-10). */
    val defaultFolderUri: String? = null,
    /** The person's own filename template, or null for the default. */
    val filenameTemplate: String? = null,
    /** The template used when the person has none of their own. */
    val defaultTemplate: String = FilenameTemplate.DEFAULT,
    /** What each preset of this format is likely to come to for this document, by preset id (M1 1.11-09). */
    val presetEstimates: Map<String, Long> = emptyMap(),
) {
    /** The shared file's name without its extension, as the template makes it for this document. */
    val fileBaseName: String?
        get() = document?.let { FilenameTemplate.resolve(filenameTemplate ?: defaultTemplate, it, pageCount) }

    /** True when the quality slider means something: an image is encoded and no size ceiling is choosing it instead. */
    val qualityApplies: Boolean
        get() = sizeTargetBytes == null &&
            format in setOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.ZIP, ExportFormat.LONG_IMAGE) && !oneBit

    /** The presets that make the format being exported, which is what the preset row offers. */
    val presetsForFormat: List<ExportPresets.Preset> get() = presets.filter { it.format == format }

    /** The pages the current range selects, which the header shows. */
    val selectedCount: Int get() = range.indices(pageCount).size

    val sizeLabelBytes: Long? get() = artifact?.sizeBytes

    val canExport: Boolean get() = selectedCount > 0 && !busy
}

sealed interface ShareAction {
    data class SetFormat(val format: ExportFormat) : ShareAction
    data class SetRangeText(val text: String) : ShareAction
    data object ClearRange : ShareAction
    data class SetIncludeTextLayer(val include: Boolean) : ShareAction
    data class SetPageSize(val preset: PaperPreset) : ShareAction

    /**
     * Sets or clears the size ceiling; null is the board's `Original`.
     *
     * It clears the artifact, like [SetFormat] and [SetPageSize] do: the estimate on screen was produced under
     * the old constraints, and leaving a stale size visible next to a new target is how a user comes to believe
     * a 1.9 MB file fits in 500 KB.
     */
    data class SetSizeTarget(val bytes: Long?) : ShareAction

    /** The JPEG quality, 40 to 100 (M1 1.11-09). */
    data class SetQuality(val quality: Int) : ShareAction

    /** The person's filename template; blank goes back to the default (M1 1.11-10). */
    data class SetFilenameTemplate(val template: String) : ShareAction

    /** Takes everything a preset carries: its format, quality, paper, text layer and size ceiling. */
    data class ApplyPreset(val id: String) : ShareAction

    /** Keeps the current settings under [name] for next time; the page range and filename are not kept. */
    data class SavePreset(val name: String) : ShareAction

    data class DeletePreset(val id: String) : ShareAction

    /** The person chose a folder for saves; null forgets it. The grant has already been taken by the screen. */
    data class SetDefaultFolder(val uri: String?) : ShareAction

    /** [count] files were written to the folder. */
    data class Saved(val count: Int) : ShareAction

    /** The file was handed to the share sheet or the print dialog. Counted, for the one review card (M1 1.25-04). */
    data object HandedOff : ShareAction
    data object Rebuild : ShareAction
    data class ExportFailed(val reasonKey: String?) : ShareAction
    data object DismissMessage : ShareAction
    data object MarkBusy : ShareAction
}

@OptIn(FlowPreview::class)
@AssistedInject
class ShareViewModel(
    @Assisted private val documentId: DocumentId,
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    /**
     * The filename template the sheet previews.
     *
     * **Qualified, and the qualifier is required rather than decorative.** Metro keys bindings by type, so
     * an unqualified `String` would collide with the next `String` this graph ever needs. The value is
     * still `FilenameTemplate.DEFAULT` — what changed is that it arrives through the graph rather than as
     * a screen parameter, so a test can supply a different template without the screen's signature
     * growing a knob for it.
     */
    @Named("filenameTemplate") private val defaultTemplate: String,
    private val presetRepository: PresetRepository,
    private val sendTo: TypedSettingsStore<SendToSettings>,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ShareViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ShareViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("ShareViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): ShareViewModel
    }

    companion object {
        /** The `CreationExtras` key the document id travels under. */
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** Long enough to swallow a slider sweep, short enough to feel immediate. */
        const val ESTIMATE_DEBOUNCE_MS = 250L

        /** Below this a scanned page's text breaks up into blocks; above 100 there is nothing. */
        const val MIN_QUALITY = 40
        const val MAX_QUALITY = 100
    }

    private val state = MutableStateFlow(ShareUiState(defaultTemplate = defaultTemplate))
    val uiState: StateFlow<ShareUiState> = state.asStateFlow()

    /** Rebuild requests, debounced so a slider sweep produces one export (FR-PDF-005). */
    private val rebuildRequests = MutableStateFlow(0)

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            sendTo.flow.collect { stored ->
                state.value = state.value.copy(
                    defaultFolderUri = stored.defaultFolderUri,
                    filenameTemplate = stored.filenameTemplate,
                )
            }
        }
        viewModelScope.launch {
            presetRepository.observe().collect { all -> state.value = state.value.copy(presets = all) }
        }
        viewModelScope.launch {
            rebuildRequests
                .debounce(ESTIMATE_DEBOUNCE_MS)
                .map { it }
                .distinctUntilChanged()
                .collect { build() }
        }
    }

    private suspend fun load() {
        val document = repository.document(documentId)
        val pages = repository.pages(documentId)
        // A table is shared as a spreadsheet unless the person asks for something else (M1 1.22-03).
        val format = when (document?.docType) {
            DocumentType.TABLE -> ExportFormat.XLSX

            // Evidence is shared with its record, which is the point of it (M1 1.23-03).
            DocumentType.EVIDENCE -> ExportFormat.EVIDENCE

            else -> state.value.format
        }
        state.value = state.value.copy(
            loading = false,
            document = document,
            pageCount = pages.size,
            format = format,
        )
        requestRebuild()
    }

    fun onAction(action: ShareAction) {
        when (action) {
            is ShareAction.SetFormat -> {
                state.value = state.value.copy(format = action.format, artifact = null, selectedPresetId = null)
                requestRebuild()
            }

            is ShareAction.SetRangeText -> {
                state.value = state.value.copy(
                    rangeText = action.text,
                    range = PageRange.parse(action.text),
                    artifact = null,
                )
                requestRebuild()
            }

            ShareAction.ClearRange -> {
                state.value = state.value.copy(rangeText = "", range = PageRange.All, artifact = null)
                requestRebuild()
            }

            is ShareAction.SetIncludeTextLayer -> {
                state.value =
                    state.value.copy(includeTextLayer = action.include, artifact = null, selectedPresetId = null)
                requestRebuild()
            }

            is ShareAction.SetPageSize -> {
                state.value = state.value.copy(pageSize = action.preset, artifact = null, selectedPresetId = null)
                requestRebuild()
            }

            is ShareAction.SetSizeTarget -> {
                state.value = state.value.copy(sizeTargetBytes = action.bytes, artifact = null, selectedPresetId = null)
                requestRebuild()
            }

            is ShareAction.SetQuality -> {
                val quality = action.quality.coerceIn(MIN_QUALITY, MAX_QUALITY)
                if (quality == state.value.quality) return
                state.value = state.value.copy(quality = quality, artifact = null, selectedPresetId = null)
                requestRebuild()
            }

            is ShareAction.SetFilenameTemplate -> {
                val template = action.template.takeIf { it.isNotBlank() && it != state.value.defaultTemplate }
                state.value = state.value.copy(filenameTemplate = template, artifact = null)
                viewModelScope.launch { sendTo.update { it.copy(filenameTemplate = template) } }
                requestRebuild()
            }

            is ShareAction.ApplyPreset -> {
                val preset = state.value.presets.firstOrNull { it.id == action.id } ?: return
                val spec = preset.specFor()
                state.value = state.value.copy(
                    format = spec.format,
                    pageSize = spec.pageSize,
                    includeTextLayer = spec.includeTextLayer,
                    sizeTargetBytes = spec.maxBytes,
                    quality = spec.quality,
                    maxLongEdgePx = spec.maxLongEdgePx,
                    oneBit = spec.oneBit,
                    selectedPresetId = preset.id,
                    artifact = null,
                )
                requestRebuild()
            }

            is ShareAction.SavePreset -> {
                val current = state.value
                viewModelScope.launch {
                    val saved = runCatching { presetRepository.save(action.name, current.toSpec(), current.presets) }
                        .getOrNull()
                    state.value = state.value.copy(selectedPresetId = saved?.id ?: state.value.selectedPresetId)
                }
            }

            is ShareAction.SetDefaultFolder -> {
                viewModelScope.launch { sendTo.update { it.copy(defaultFolderUri = action.uri) } }
            }

            ShareAction.HandedOff -> {
                viewModelScope.launch { sendTo.update { it.copy(handedOff = it.handedOff + 1) } }
            }

            is ShareAction.Saved -> {
                viewModelScope.launch { sendTo.update { it.copy(handedOff = it.handedOff + 1) } }
                state.value = state.value.copy(busy = false, messageKey = "saved")
            }

            is ShareAction.DeletePreset -> {
                viewModelScope.launch { presetRepository.delete(action.id) }
                if (state.value.selectedPresetId == action.id) {
                    state.value = state.value.copy(selectedPresetId = null)
                }
            }

            ShareAction.Rebuild -> {
                requestRebuild()
            }

            is ShareAction.ExportFailed -> {
                state.value = state.value.copy(messageKey = action.reasonKey, busy = false)
            }

            ShareAction.DismissMessage -> {
                state.value = state.value.copy(messageKey = null)
            }

            ShareAction.MarkBusy -> {
                state.value = state.value.copy(busy = true)
            }
        }
    }

    private fun requestRebuild() {
        state.value = state.value.copy(estimating = true)
        rebuildRequests.value = rebuildRequests.value + 1
    }

    /**
     * Builds the artifact.
     *
     * The exporter caches on the spec, so returning to a format the user already looked at is
     * instant, and the size the sheet shows is the size of the file that will actually be shared.
     */
    private suspend fun build() {
        val current = state.value
        val document = current.document ?: return
        if (current.selectedCount == 0) {
            state.value = current.copy(estimating = false, artifact = null)
            return
        }
        val spec = current.toSpec()
        val exported = exportDocument.export(document, spec)
        state.value = if (exported.isSuccess) {
            val artifact = exported.getOrNull()
            // Measured once, the current file says how big this document is; each preset's size follows from it.
            val estimates = if (artifact == null || artifact.parts > 1) {
                emptyMap()
            } else {
                state.value.presetsForFormat.associate { it.id to SizeModel.predict(spec, artifact.sizeBytes, it) }
            }
            state.value.copy(estimating = false, artifact = artifact, messageKey = null, presetEstimates = estimates)
        } else {
            state.value.copy(
                estimating = false,
                artifact = null,
                messageKey = exported.failureKey(),
            )
        }
    }
    /** The build the user actually asked for, after the debounce. */
    suspend fun buildNow(): ExportArtifact? {
        build()
        return state.value.artifact
    }

    private fun ShareUiState.toSpec(): ExportSpec = ExportSpec(
        format = format,
        pageRange = range,
        filename = fileBaseName,
        pageSize = pageSize,
        includeTextLayer = includeTextLayer,
        quality = quality,
        maxBytes = sizeTargetBytes,
        maxLongEdgePx = maxLongEdgePx,
        oneBit = oneBit,
    )
}

/** Kept so the sheet can name the failure it saw without a string resource round-trip. */
internal fun OsResult<ExportArtifact>.failureKey(): String =
    errorOrNull()?.messageKey ?: "export_failed"
