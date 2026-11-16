// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.launchSafely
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
import app.openscanner.core.domain.export.SharedDocument
import app.openscanner.core.domain.export.SizeModel
import app.openscanner.core.domain.export.pagesNotDrawn
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.pdf.PdfPasswords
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
    /** The 1-based pages a failed export could not draw; the sheet offers Retry and "Export without page N" for them (A4c-010). */
    val messagePages: List<Int> = emptyList(),
    /** The 0-based pages the export leaves out, set by "Export without page N" (ExportSpec.skipPages). */
    val skipPages: Set<Int> = emptySet(),
    /** How many documents this share is for: more than one for a multi-select share (A10a-010). */
    val documentCount: Int = 1,
    /** Every document of the share with its page count, in the order chosen; the first is [document]. */
    val sharedDocuments: List<SharedDocument> = emptyList(),
    /**
     * True for "One PDF" (the default for two or more documents as a PDF), false for "Separate files" (A10a-010). Only a PDF is made as one
     * file of several documents; another format is always a file for each document.
     */
    val combine: Boolean = true,
    /** The words the combined file's name ends with for the other documents, with %d for their count, from the screen's string resource. */
    val moreWords: String = "",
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
    /**
     * True once the share-safe check has read the pages, or is off. A share waits for it (see [canExport]), so the quick share from the
     * review cannot go before the offer that would have come first has been shown (A10a-001).
     */
    val piiChecked: Boolean = false,
    /** The apps the person has shared to from this app, as "Recent" lists them, newest first (R.9, D8). */
    val recentApps: List<RecentShareTarget> = emptyList(),
    /** The words a masked copy's name ends with, from the screen's string resource, so the name is in the reader's language. */
    val maskedSuffix: String = "",
    /**
     * True when the person asked for this one share's PDF to open only with a password (A10b-103). The password is held in this
     * state alone: it is never saved, never put in the saved state, and is gone when the sheet closes.
     */
    val protectOn: Boolean = false,
    val oneOffPassword: String = "",
    /** The password typed a second time, so a typo does not lock the recipient out. */
    val oneOffConfirm: String = "",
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

    /** True for a share of more than one document, which takes all of their pages: the range row is for one document only. */
    val multi: Boolean get() = documentCount > 1

    /** True when the share is one PDF made of several documents (the "One PDF" switch, and a PDF). */
    val combined: Boolean get() = multi && combine && format == ExportFormat.PDF

    /** The pages the current range selects, less any the person left out, which the header shows. A share of several takes every page. */
    val selectedCount: Int get() = if (multi) pageCount else range.indices(pageCount).count { it !in skipPages }

    /** True when the typed range names a page the document does not have. Such a range is refused, not clamped to the last page. */
    val rangeOutside: Boolean get() = !multi && rangeIsOutside(rangeText, pageCount)

    val sizeLabelBytes: Long? get() = artifact?.sizeBytes

    /** True when the one-off password applies: asked for, and the file is a PDF (the one format a password can protect). */
    val protectAsked: Boolean get() = protectOn && format == ExportFormat.PDF

    /**
     * What keeps the one-off password from protecting the file (`pdf_password_empty`, `pdf_password_too_long`,
     * `pdf_password_mismatch`), or null when it can. Only asked while [protectAsked].
     */
    val passwordProblem: String?
        get() = if (protectAsked) PdfPasswords.problem(oneOffPassword, oneOffPassword, oneOffConfirm) else null

    /** True when the shared file is the password-protected copy. */
    val protecting: Boolean get() = protectAsked && passwordProblem == null

    /**
     * A share that asked for a password waits for one that works: a file is never sent open because the field was left empty. A share also
     * waits for the share-safe check to have read the pages, so nothing goes before its offer can be shown (A10a-001). And while the offer
     * is open a share waits for the masked or the original choice, so the check is not decoration (A10a-012).
     */
    val canExport: Boolean get() = selectedCount > 0 && !busy && !rangeOutside && piiChecked && !shareSafeOffered &&
        (!protectAsked || passwordProblem == null)

    /**
     * True when a saved place (a queued send) may take the pages now. The queue builds a place's file from its own settings: it cannot
     * carry a masked copy, this share's password, or wait for the answer to the offer. So a place sends at once only when the check has
     * read the pages, nothing is waiting for an answer, and no masked copy or password is asked for. Otherwise the place's adjust step
     * opens, and that step says what to do (A10a-012). The page range and the selection do not reach a place, so they do not gate it.
     * Save to phone is the one place that can still take a masked or protected copy: the sheet saves the file it built itself (DT6-A6).
     */
    val placeCanSend: Boolean get() = piiChecked && !busy && !shareSafeOffered && !maskedCopy && !protectAsked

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

    /** [count] files were written to the folder, or to the one file the person named in "Save as" (F2). */
    data class Saved(val count: Int) : ShareAction

    /** The file was handed to the share sheet or the print dialog. Counted, for the one review card (M1 1.25-04); the sheet is free again. */
    data object HandedOff : ShareAction

    /** A share that started (MarkBusy) ended without handing anything over, for a reason the sheet already shows or none at all. */
    data object ClearBusy : ShareAction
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

    /** "One PDF" (true) or "Separate files" (false) for a share of several documents (A10a-010). */
    data class SetCombine(val combine: Boolean) : ShareAction

    /** The words a combined file's name ends with for the other documents, with %d for their count, as the screen's resource gives them. */
    data class SetMoreWords(val words: String) : ShareAction

    /** Turns "Protect with a password" on or off for this share (A10b-103). Off forgets what was typed. */
    data class SetProtect(val on: Boolean) : ShareAction

    data class SetOneOffPassword(val password: String) : ShareAction

    data class SetOneOffConfirm(val confirm: String) : ShareAction

    /** Builds the same export again, bypassing the cache (the sheet's Retry after pages could not be drawn). */
    data object RetryExport : ShareAction

    /** Leaves these 1-based pages out of the export and builds it again (the sheet's "Export without page N"). */
    data class ExportWithoutPages(val pages: List<Int>) : ShareAction
}

/** True when changing to [format] drops a masked copy that was hiding something: the offer is then asked again. */
private fun ShareUiState.unmaskedBy(format: ExportFormat): Boolean =
    maskedCopy && format !in MASKABLE_FORMATS && piiFindings.isNotEmpty()

/** The formats a masked copy can be: each is a picture or carries one, so a blacked-out region cannot leave its text behind. */
private val MASKABLE_FORMATS = setOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.LONG_IMAGE)

/**
 * Drops the notes that say a share must wait: "choose masked or original" once the person has answered, and "still checking" once the
 * check has finished. Any other message stays, since it is about something else.
 */
private fun ShareUiState.withoutWaitingNote(): ShareUiState =
    if (messageKey == ShareViewModel.MESSAGE_CHOOSE_FIRST ||
        messageKey == ShareViewModel.MESSAGE_CHECKING
    )
        copy(messageKey = null)
    else
        this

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
    /** The other documents of a share of several, after [documentId], in the order chosen. Empty for one document (A10a-010). */
    @Assisted private val moreDocumentIds: List<DocumentId>,
    /** The one page a table's Share is for (A8b-012): the share starts on that page. Null for the whole document. */
    @Assisted private val pageId: String?,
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
    /** Writes the password-protected copy of a one-off protected share, the same way a profile's send protects its PDF. */
    private val protector: SendSource,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ShareViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ShareViewModel = create(
            extras.get(DOCUMENT_ID) ?: error("ShareViewModel needs $DOCUMENT_ID"),
            extras.get(MORE_DOCUMENT_IDS).orEmpty(),
            extras.get(PAGE_ID),
        )

        fun create(
            @Assisted documentId: DocumentId,
            @Assisted moreDocumentIds: List<DocumentId>,
            @Assisted pageId: String?,
        ): ShareViewModel
    }

    companion object {
        /** The `CreationExtras` key the document id travels under. */
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** The `CreationExtras` key the other documents of a share of several travel under, in the order chosen (A10a-010). */
        val MORE_DOCUMENT_IDS: CreationExtras.Key<List<DocumentId>> = object : CreationExtras.Key<List<DocumentId>> {}

        /** The `CreationExtras` key the one table page a share is for travels under (A8b-012); absent for the whole document. */
        val PAGE_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}

        /** Long enough to swallow a slider sweep, short enough to feel immediate. */
        const val ESTIMATE_DEBOUNCE_MS = 250L

        /** The sheet's words for a one-off password that could not be applied (see [buildNow]). */
        const val MESSAGE_PROTECT_FAILED = "protect_failed"

        /** The sheet asks for the masked or original answer before anything is sent (see [buildNow]). */
        const val MESSAGE_CHOOSE_FIRST = "share_safe_choose_first"

        /** The pages are still being read for personal numbers, so nothing is sent yet (see [buildNow]). */
        const val MESSAGE_CHECKING = "share_safe_checking"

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

    /** Set by Retry: the next build bypasses the export's cache. */
    @Volatile
    private var forceBuild = false

    init {
        viewModelScope.launchSafely("ShareViewModel.init") { load() }
        viewModelScope.launchSafely("ShareViewModel.init") {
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
        viewModelScope.launchSafely("ShareViewModel.init") {
            presetRepository.observe().collect { all -> state.update { it.copy(presets = all) } }
        }
        viewModelScope.launchSafely("ShareViewModel.init") {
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
        // Each document with the pages the share counts for it. A PDF document has no page rows, so its count is the PDF's own, and it is
        // sent whole (see [isPdfDocument]).
        val loaded = (listOf(documentId) + moreDocumentIds).mapNotNull { id ->
            val document = repository.document(id) ?: return@mapNotNull null
            val pageCount = if (document.kind == DocumentKind.PDF) document.pageCount else repository.pages(id).size
            SharedDocument(document, pageCount)
        }
        val document = loaded.firstOrNull()?.document
        // A table is shared as a spreadsheet unless the person asks for something else (M1 1.22-03). A share of several is not one table's.
        val format = when {
            loaded.size > 1 -> state.value.format

            document?.docType == DocumentType.TABLE -> ExportFormat.XLSX

            // Evidence is shared with its record, which is the point of it (M1 1.23-03).
            document?.docType == DocumentType.EVIDENCE -> ExportFormat.EVIDENCE

            else -> state.value.format
        }
        // A table's Share is for the page on screen (A8b-012): the range starts on that page, and the person can widen it.
        val onePage: Int? = pageId?.let { wanted ->
            repository.pages(documentId).indexOfFirst { page -> page.id.value == wanted }.takeIf { index -> index >= 0 }
        }
        state.update {
            it.copy(
                loading = false,
                document = document,
                sharedDocuments = loaded,
                documentCount = maxOf(1, loaded.size),
                pageCount = loaded.sumOf { part -> part.pageCount },
                format = format,
                range = onePage?.let { index -> PageRange.Single(index) } ?: it.range,
                rangeText = onePage?.let { index -> (index + 1).toString() } ?: it.rangeText,
            )
        }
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
        if (!checkOn) {
            state.update { it.copy(piiChecked = true) }
            return
        }
        // The pages of every document in the share, counted together in the order the share lists them, which is how its masks count them.
        var offset = 0
        val recorded = state.value.sharedDocuments.flatMap { part ->
            val start = offset
            offset += part.pageCount
            repository.pages(part.document.id).mapNotNull { page -> ocr.readRecorded(page)?.let { (start + page.index) to it } }
        }
        val findings = withContext(Dispatchers.Default) {
            recorded.flatMap { (pageIndex, result) -> PiiDetector.detect(pageIndex, result) }
        }
        // Read the state after the scan: the person may have turned the check off while it ran, and that choice wins.
        state.update { current ->
            if (!current.shareSafeCheck) {
                current.copy(piiChecked = true).withoutWaitingNote()
            } else {
                current.copy(
                    piiFindings = findings,
                    maskedIds = findings.map { it.id }.toSet(),
                    shareSafeOffered = findings.isNotEmpty() && !current.maskedCopy,
                    piiChecked = true,
                ).withoutWaitingNote()
            }
        }
    }

    fun onAction(action: ShareAction) {
        when (action) {
            is ShareAction.SetFormat -> {
                // A text or spreadsheet copy cannot be masked, so choosing one returns the sheet to the original. The masked copy was
                // the answer to the offer, so the offer opens again: the numbers never go out in the new format unasked (DT6-A6).
                val current = state.value
                val masked = current.maskedCopy && action.format in MASKABLE_FORMATS
                state.value = current.copy(
                    format = action.format,
                    artifact = null,
                    selectedPresetId = null,
                    maskedCopy = masked,
                    shareSafeOffered = current.shareSafeOffered || current.unmaskedBy(action.format),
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
                ).withoutWaitingNote()
                requestRebuild()
            }

            ShareAction.UseOriginal -> {
                state.value = state.value.copy(maskedCopy = false, shareSafeOffered = false, artifact = null).withoutWaitingNote()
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
                viewModelScope.launchSafely("ShareViewModel.onAction") { sendTo.update { it.copy(shareSafeCheck = action.on) } }
                val current = state.value
                if (action.on) {
                    // Turned on, the pages are read again before a share can go.
                    state.value = current.copy(shareSafeCheck = true, piiChecked = false)
                    viewModelScope.launchSafely("ShareViewModel.onAction") { scanForPii(checkOn = true) }
                } else {
                    // Turned off: nothing is offered, and a masked copy the sheet was showing goes back to the original.
                    state.value = current.copy(
                        shareSafeCheck = false,
                        piiFindings = emptyList(),
                        maskedIds = emptySet(),
                        maskedCopy = false,
                        shareSafeOffered = false,
                        // Off means nothing is to be read, so there is nothing for a share to wait for.
                        piiChecked = true,
                        artifact = null,
                    ).withoutWaitingNote()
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
                viewModelScope.launchSafely("ShareViewModel.onAction") { sendTo.update { it.copy(filenameTemplate = template) } }
                requestRebuild()
            }

            is ShareAction.ApplyPreset -> {
                val preset = state.value.presets.firstOrNull { it.id == action.id } ?: return
                val spec = preset.specFor()
                state.value = state.value.copy(
                    format = spec.format,
                    maskedCopy = state.value.maskedCopy && spec.format in MASKABLE_FORMATS,
                    shareSafeOffered = state.value.shareSafeOffered || state.value.unmaskedBy(spec.format),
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
                viewModelScope.launchSafely("ShareViewModel.onAction") {
                    val saved = runCatching { presetRepository.save(action.name, current.toSpec(), current.presets) }
                        .getOrNull()
                    // A preset that could not be written is said, rather than the chip quietly doing nothing.
                    state.value = if (saved == null) {
                        state.value.copy(messageKey = "preset_save_failed")
                    } else {
                        state.value.copy(selectedPresetId = saved.id)
                    }
                }
            }

            is ShareAction.SetDefaultFolder -> {
                viewModelScope.launchSafely("ShareViewModel.onAction") { sendTo.update { it.copy(defaultFolderUri = action.uri) } }
            }

            ShareAction.HandedOff -> {
                viewModelScope.launchSafely("ShareViewModel.onAction") { sendTo.update { it.copy(handedOff = it.handedOff + 1) } }
                state.value = state.value.copy(busy = false)
            }

            ShareAction.ClearBusy -> {
                state.value = state.value.copy(busy = false)
            }

            is ShareAction.Saved -> {
                viewModelScope.launchSafely("ShareViewModel.onAction") { sendTo.update { it.copy(handedOff = it.handedOff + 1) } }
                state.value = state.value.copy(busy = false, messageKey = "saved")
            }

            is ShareAction.DeletePreset -> {
                viewModelScope.launchSafely("ShareViewModel.onAction") { presetRepository.delete(action.id) }
                if (state.value.selectedPresetId == action.id) {
                    state.value = state.value.copy(selectedPresetId = null)
                }
            }

            ShareAction.Rebuild -> {
                requestRebuild()
            }

            is ShareAction.SetMaskedSuffix -> {
                // The suffix is part of the file's name, so a change while a masked copy is on screen is a new file to build.
                val current = state.value
                state.value = current.copy(maskedSuffix = action.suffix)
                if (current.maskedSuffix != action.suffix && current.masking) requestRebuild()
            }

            is ShareAction.SetCombine -> {
                state.value = state.value.copy(combine = action.combine, artifact = null)
                requestRebuild()
            }

            is ShareAction.SetMoreWords -> {
                // The words are part of a combined file's name, so a change while one is on screen is a new file to build.
                val current = state.value
                state.value = current.copy(moreWords = action.words)
                if (current.moreWords != action.words && current.combined) requestRebuild()
            }

            is ShareAction.SetProtect -> {
                // The password changes the shared copy, not the export, so the estimate and the cached file stand as they are.
                state.update {
                    if (action.on) it.copy(protectOn = true) else it.copy(protectOn = false, oneOffPassword = "", oneOffConfirm = "")
                }
            }

            is ShareAction.SetOneOffPassword -> {
                state.update { it.copy(oneOffPassword = action.password) }
            }

            is ShareAction.SetOneOffConfirm -> {
                state.update { it.copy(oneOffConfirm = action.confirm) }
            }

            is ShareAction.ExportFailed -> {
                state.value = state.value.copy(messageKey = action.reasonKey, busy = false)
            }

            ShareAction.DismissMessage -> {
                state.value = state.value.copy(messageKey = null, messagePages = emptyList())
            }

            ShareAction.RetryExport -> {
                forceBuild = true
                requestRebuild()
            }

            is ShareAction.ExportWithoutPages -> {
                state.value = state.value.copy(
                    skipPages = state.value.skipPages + action.pages.map { it - 1 }.filter { it >= 0 },
                    messageKey = null,
                    messagePages = emptyList(),
                    artifact = null,
                )
                requestRebuild()
            }

            ShareAction.MarkBusy -> {
                state.value = state.value.copy(busy = true)
            }

            is ShareAction.RecordRecent -> {
                val target = RecentShareTarget(action.packageName, action.className, System.currentTimeMillis())
                viewModelScope.launchSafely("ShareViewModel.onAction") {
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
            // A document that has gone (deleted while the sheet is open) has no file to build: the sheet stops estimating rather than spin.
            val document = current.document ?: run {
                state.value = current.copy(estimating = false, artifact = null)
                return
            }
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
            val force = forceBuild
            forceBuild = false
            val exported = when {
                current.combined -> exportDocument.exportCombined(
                    current.sharedDocuments,
                    spec,
                    nameSuffix = current.moreWords.takeIf { it.isNotEmpty() }?.format(current.documentCount - 1).orEmpty(),
                    force = force,
                )

                current.multi -> exportDocument.exportSeparate(current.sharedDocuments, spec, force = force)

                else -> exportDocument.export(document, spec, force = force)
            }
            // The person may have changed the format, the range or the size while this file was built. The file is then for settings
            // that are no longer on screen, and the change has queued a newer build, so this one is dropped rather than shown as the file.
            if (state.value.toSpec() != spec) return
            state.value = if (exported.isSuccess) {
                val artifact = exported.getOrNull()
                // Measured once, the current file says how big this document is; each preset's size follows from it. Under a size ceiling the
                // export is built at whatever quality, resolution or bit depth fits, so the estimate is scaled from the spec the file was
                // actually built at (A10b-201), not the one asked for. A set of parts has no single spec, so it gets no estimates.
                val estimates = if (artifact == null || artifact.parts > 1) {
                    emptyMap()
                } else {
                    val built = artifact.effectiveSpec ?: spec
                    state.value.presetsForFormat.associate { it.id to SizeModel.predict(built, artifact.sizeBytes, it) }
                }
                state.value.copy(
                    estimating = false,
                    artifact = artifact,
                    messageKey = null,
                    messagePages = emptyList(),
                    presetEstimates = estimates,
                )
            } else {
                state.value.copy(
                    estimating = false,
                    artifact = null,
                    messageKey = exported.failureKey(),
                    messagePages = exported.errorOrNull()?.pagesNotDrawn.orEmpty(),
                    presetEstimates = emptyMap(),
                )
            }
        }
    }

    /**
     * The file for the settings on screen, built now and not after the debounce: the share button, the recent apps, a hand-off and
     * Save to phone call it. It waits behind a rebuild already running (one build at a time), and returns null when the file was
     * dropped because the settings changed.
     *
     * With "Protect with a password" on (A10b-103) it is the protected copy, written beside the export with the password as its user
     * password and a keyed owner password, exactly as a profile's send protects its PDF. A share that asked for a password and cannot
     * have one (a problem with the password, a part that would not protect, a write that failed) returns null and says why: it never falls
     * back to the open file.
     */
    suspend fun buildNow(): ExportArtifact? {
        val gate = state.value
        // Nothing is sent past the check or its offer (A10a-001, A10a-012). The sheet's own buttons wait for both already, but the
        // hand-off and recent-app routes are reached from rows that do not, so the gate is here, where every send is built.
        // Each refusal says why.
        if (!gate.piiChecked) {
            state.update { it.copy(messageKey = MESSAGE_CHECKING) }
            return null
        }
        if (gate.shareSafeOffered) {
            state.update { it.copy(messageKey = MESSAGE_CHOOSE_FIRST) }
            return null
        }
        // A share that asked for a password waits for one that works, and the sheet names the problem (never a silent no-op).
        gate.passwordProblem?.let { problem ->
            state.update { it.copy(messageKey = problem) }
            return null
        }
        build()
        val current = state.value
        val artifact = current.artifact ?: return null
        if (!current.protectAsked) return artifact
        // A folder of parts is protected part by part, as the queue protects one (SendSource.protect), so the parts are shared as protected files.
        val locked = protector.protect(artifact, current.oneOffPassword).getOrNull()
        if (locked == null) state.update { it.copy(messageKey = MESSAGE_PROTECT_FAILED) }
        return locked
    }

    private fun ShareUiState.toSpec(): ExportSpec = ExportSpec(
        format = format,
        // A share of several documents takes every page of each; the range row is for one document.
        pageRange = if (multi) PageRange.All else range,
        // A masked copy says so in its name, so it is never taken for the original. A share of several is named by the template, which each
        // document resolves for itself (and a combined file adds its own words after the first document's name).
        filename = when {
            multi -> (filenameTemplate ?: defaultTemplate) + (if (masking) maskedSuffix else "")
            masking && fileBaseName != null -> "$fileBaseName$maskedSuffix"
            else -> fileBaseName
        },
        pageSize = pageSize,
        // The text layer is the recognised text, which is exactly what a masked copy must not carry under the blacked-out words.
        includeTextLayer = includeTextLayer && !masking,
        quality = quality,
        maxBytes = sizeTargetBytes,
        maxLongEdgePx = maxLongEdgePx,
        oneBit = oneBit,
        masks = if (masking) maskPlan else emptyList(),
        skipPages = if (multi) emptySet() else skipPages,
    )
}

/** Kept so the sheet can name the failure it saw without a string resource round-trip. */
internal fun OsResult<ExportArtifact>.failureKey(): String =
    errorOrNull()?.messageKey ?: "export_failed"
