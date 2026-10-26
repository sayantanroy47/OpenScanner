// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.RecentShareRules
import app.openscanner.core.datastore.sendto.RecentShareTarget
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageMask
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.export.SizeModel
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.pii.PiiDetector
import app.openscanner.core.domain.pii.PiiFinding
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    /** What the share-safe check found on the pages, in reading order; empty when it found nothing or is turned off (FR-SND-018). */
    val piiFindings: List<PiiFinding> = emptyList(),
    /** The findings the masked copy hides, by [PiiFinding.id]. Every finding starts in it: hiding is the default, showing is a choice. */
    val maskedIds: Set<String> = emptySet(),
    /** True while the copy that is shared is the masked one. */
    val maskedCopy: Boolean = false,
    /** True from the moment the check finds something until the person answers, so the offer shows before the share button. */
    val shareSafeOffered: Boolean = false,
    /** The share-safe check's setting; the person can turn it off, and the choice is kept (FR-SND-018). */
    val shareSafeCheck: Boolean = true,
    /** The apps the person has shared to from this app, as "Recent" lists them, newest first (R.9, D8). */
    val recentApps: List<RecentShareTarget> = emptyList(),
    /** The words a masked copy's name ends with, from the screen's string resource, so the name is in the reader's language. */
    val maskedSuffix: String = "",
) {
    /** The shared file's name without its extension, as the template makes it for this document. */
    val fileBaseName: String?
        get() = document?.let { FilenameTemplate.resolve(filenameTemplate ?: defaultTemplate, it, pageCount) }

    /** The masks the masked copy paints: each selected finding's regions, grouped by page. */
    val maskPlan: List<PageMask>
        get() = piiFindings
            .filter { it.id in maskedIds }
            .groupBy { it.pageIndex }
            .map { (pageIndex, found) -> PageMask(pageIndex, found.flatMap { it.regions }) }

    /** True when the copy shared is masked: asked for, in a format a picture can carry, with something to hide. */
    val masking: Boolean get() = maskedCopy && format in MASKABLE_FORMATS && maskPlan.isNotEmpty()

    /** True when the quality slider means something: an image is encoded and no size ceiling is choosing it instead. */
    val qualityApplies: Boolean
        get() = sizeTargetBytes == null &&
            format in setOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.ZIP, ExportFormat.LONG_IMAGE) && !oneBit

    /** The presets that make the format being exported, which is what the preset row offers. */
    val presetsForFormat: List<ExportPresets.Preset> get() = presets.filter { it.format == format }

    /** The pages the current range selects, which the header shows. */
    val selectedCount: Int get() = range.indices(pageCount).size

    /** True when the typed range names a page the document does not have. Such a range is refused, not clamped to the last page. */
    val rangeOutside: Boolean get() = rangeIsOutside(rangeText, pageCount)

    val sizeLabelBytes: Long? get() = artifact?.sizeBytes

    val canExport: Boolean get() = selectedCount > 0 && !busy && !rangeOutside

    /** A PDF document is shared as its own file, whole: no page range applies to it. */
    val isPdfDocument: Boolean get() = document?.kind == DocumentKind.PDF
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

    /**
     * The person chose the masked copy: each selected finding is blacked out on the picture and the copy is shared in place of
     * the original (FR-SND-018). A table or a text format cannot carry a picture, so the copy is a PDF then.
     */
    data object UseMaskedCopy : ShareAction

    /** The person shares the original as it is, or closes the offer. */
    data object UseOriginal : ShareAction

    /** Hides a finding in the masked copy, or shows it again. */
    data class ToggleFinding(val id: String) : ShareAction

    /** Turns the share-safe check on or off; the choice is kept for next time. */
    data class SetShareSafeCheck(val on: Boolean) : ShareAction

    /** The person shared to the app [packageName]/[className] from its own row under "Recent" (R.9, D8): it is listed first from now on. */
    data class RecordRecent(val packageName: String, val className: String) : ShareAction

    /** The words a masked copy's name ends with, as the screen's string resource gives them; the sheet sends them once it opens. */
    data class SetMaskedSuffix(val suffix: String) : ShareAction
}

/** The formats a masked copy can be: each is a picture or carries one, so a blacked-out region cannot leave its text behind. */
private val MASKABLE_FORMATS = setOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.ZIP, ExportFormat.LONG_IMAGE)

/**
 * True when a typed page range names a page the document does not have: "50" of a 12-page document, or "0". A range still being typed
 * ("2-", or "-") is not refused, because it is not finished yet; the range it will be is checked when it is.
 */
internal fun rangeIsOutside(text: String, pageCount: Int): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) return false
    val numbers = trimmed.split('-', limit = 2).map { it.trim().toIntOrNull() ?: return false }
    return numbers.any { it <= 0 || it > pageCount }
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
    /** The text each page was recognised as, which the share-safe check reads (FR-AI-018). */
    private val ocr: OcrJob,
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

    /**
     * The debounced rebuild that is running, if any. A change to the share's settings cancels it at once, rather than letting an export for
     * settings that are no longer on screen run to its end first. The share button's own build is not this job, so it is never cancelled here.
     */
    @Volatile
    private var rebuilding: Job? = null

    /**
     * One build at a time. The debounced rebuild and the share button's own build both write the export's fixed staging names, so two
     * at once could finish with one of them truncated; queued, the second finds the first's file in the cache and does no work.
     */
    private val buildLock = Mutex()

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            // Each write below is an atomic update: the PII scan finishes on another thread, and a plain read-then-write here could
            // drop its offer (or it could drop these) when the two land together.
            sendTo.flow.collect { stored ->
                state.update {
                    it.copy(
                        defaultFolderUri = stored.defaultFolderUri,
                        filenameTemplate = stored.filenameTemplate,
                        shareSafeCheck = stored.shareSafeCheck,
                        recentApps = RecentShareRules.shown(stored.recentShareTargets),
                    )
                }
            }
        }
        viewModelScope.launch {
            presetRepository.observe().collect { all -> state.update { it.copy(presets = all) } }
        }
        viewModelScope.launch {
            rebuildRequests
                .debounce(ESTIMATE_DEBOUNCE_MS)
                .map { it }
                .distinctUntilChanged()
                // collectLatest: a newer request cancels a build that is still running for settings that are no longer on screen, so the
                // superseded export does not run to its end first.
                .collectLatest {
                    rebuilding = currentCoroutineContext()[Job]
                    build()
                }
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
        // A PDF document has no page rows: its count is the PDF's own, and it is sent whole (see [isPdfDocument]).
        val pageCount = if (document?.kind == DocumentKind.PDF) document.pageCount else pages.size
        state.update { it.copy(loading = false, document = document, pageCount = pageCount, format = format) }
        requestRebuild()
        scanForPii(checkOn = sendTo.get().shareSafeCheck)
    }

    /**
     * Reads the recorded text of every page and looks for personal numbers in it (FR-SND-018).
     *
     * It runs once the sheet is open, so the offer is in front of the person before they reach the share button. A page
     * with no recorded text (not yet recognised, or no text at all) has nothing to find, and says nothing. [checkOn] is the
     * stored setting, passed in rather than read from the state, which may not have heard the store yet.
     */
    private suspend fun scanForPii(checkOn: Boolean) {
        if (!checkOn) return
        val recorded = repository.pages(documentId).mapNotNull { page -> ocr.readRecorded(page)?.let { page.index to it } }
        val findings = withContext(Dispatchers.Default) {
            recorded.flatMap { (pageIndex, result) -> PiiDetector.detect(pageIndex, result) }
        }
        // Read the state after the scan: the person may have turned the check off while it ran, and that choice wins.
        state.update { current ->
            if (!current.shareSafeCheck) {
                current
            } else {
                current.copy(
                    piiFindings = findings,
                    maskedIds = findings.map { it.id }.toSet(),
                    shareSafeOffered = findings.isNotEmpty() && !current.maskedCopy,
                )
            }
        }
    }

    fun onAction(action: ShareAction) {
        when (action) {
            is ShareAction.SetFormat -> {
                // A text or spreadsheet copy cannot be masked, so choosing one returns the sheet to the original.
                val masked = state.value.maskedCopy && action.format in MASKABLE_FORMATS
                state.value = state.value.copy(
                    format = action.format,
                    artifact = null,
                    selectedPresetId = null,
                    maskedCopy = masked,
                )
                requestRebuild()
            }

            ShareAction.UseMaskedCopy -> {
                val current = state.value
                // The masked copy is a picture, so a format that cannot carry one becomes a PDF of the same pages.
                val format = if (current.format in MASKABLE_FORMATS) current.format else ExportFormat.PDF
                state.value = current.copy(
                    format = format,
                    maskedCopy = true,
                    shareSafeOffered = false,
                    artifact = null,
                    selectedPresetId = null,
                )
                requestRebuild()
            }

            ShareAction.UseOriginal -> {
                state.value = state.value.copy(maskedCopy = false, shareSafeOffered = false, artifact = null)
                requestRebuild()
            }

            is ShareAction.ToggleFinding -> {
                val current = state.value
                val ids = if (action.id in current.maskedIds) {
                    current.maskedIds - action.id
                } else {
                    current.maskedIds + action.id
                }
                state.value = current.copy(maskedIds = ids, artifact = if (current.maskedCopy) null else current.artifact)
                if (current.maskedCopy) requestRebuild()
            }

            is ShareAction.SetShareSafeCheck -> {
                viewModelScope.launch { sendTo.update { it.copy(shareSafeCheck = action.on) } }
                val current = state.value
                if (action.on) {
                    state.value = current.copy(shareSafeCheck = true)
                    viewModelScope.launch { scanForPii(checkOn = true) }
                } else {
                    // Turned off: nothing is offered, and a masked copy the sheet was showing goes back to the original.
                    state.value = current.copy(
                        shareSafeCheck = false,
                        piiFindings = emptyList(),
                        maskedIds = emptySet(),
                        maskedCopy = false,
                        shareSafeOffered = false,
                        artifact = null,
                    )
                    requestRebuild()
                }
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
                    maskedCopy = state.value.maskedCopy && spec.format in MASKABLE_FORMATS,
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

            is ShareAction.SetMaskedSuffix -> {
                state.value = state.value.copy(maskedSuffix = action.suffix)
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

            is ShareAction.RecordRecent -> {
                val target = RecentShareTarget(action.packageName, action.className, System.currentTimeMillis())
                viewModelScope.launch {
                    sendTo.update { it.copy(recentShareTargets = RecentShareRules.recorded(it.recentShareTargets, target)) }
                }
            }
        }
    }

    private fun requestRebuild() {
        state.value = state.value.copy(estimating = true)
        // The export in flight is for the previous settings: it is cancelled now, and the debounced request builds the current ones.
        rebuilding?.cancel()
        rebuildRequests.value = rebuildRequests.value + 1
    }

    /**
     * Builds the artifact.
     *
     * The exporter caches on the spec, so returning to a format the user already looked at is
     * instant, and the size the sheet shows is the size of the file that will actually be shared.
     */
    private suspend fun build() {
        buildLock.withLock {
            val current = state.value
            val document = current.document ?: return
            if (current.selectedCount == 0) {
                state.value = current.copy(estimating = false, artifact = null)
                return
            }
            // A range naming pages the document does not have is said, not exported as the last page.
            if (current.rangeOutside) {
                state.value = current.copy(estimating = false, artifact = null, messageKey = "pages_outside")
                return
            }
            // A masked copy with nothing selected to hide would be the original under a masked name. It is not built.
            if (current.maskedCopy && !current.masking) {
                state.value = current.copy(estimating = false, artifact = null, messageKey = "share_safe_none_selected")
                return
            }
            val spec = current.toSpec()
            // Checked again just before the export starts: a change since the snapshot above means this build is for settings no longer shown.
            currentCoroutineContext().ensureActive()
            if (state.value.toSpec() != spec) return
            val exported = exportDocument.export(document, spec)
            // The person may have changed the format, the range or the size while this file was built. The file is then for settings
            // that are no longer on screen, and the change has queued a newer build, so this one is dropped rather than shown as the file.
            if (state.value.toSpec() != spec) return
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
    }
    /** The build the user actually asked for, after the debounce. */
    suspend fun buildNow(): ExportArtifact? {
        build()
        return state.value.artifact
    }

    private fun ShareUiState.toSpec(): ExportSpec = ExportSpec(
        format = format,
        pageRange = range,
        // A masked copy says so in its name, so it is never taken for the original.
        filename = if (masking && fileBaseName != null) "$fileBaseName$maskedSuffix" else fileBaseName,
        pageSize = pageSize,
        // The text layer is the recognised text, which is exactly what a masked copy must not carry under the blacked-out words.
        includeTextLayer = includeTextLayer && !masking,
        quality = quality,
        maxBytes = sizeTargetBytes,
        maxLongEdgePx = maxLongEdgePx,
        oneBit = oneBit,
        masks = if (masking) maskPlan else emptyList(),
    )
}

/** Kept so the sheet can name the failure it saw without a string resource round-trip. */
internal fun OsResult<ExportArtifact>.failureKey(): String =
    errorOrNull()?.messageKey ?: "export_failed"
