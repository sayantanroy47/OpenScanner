// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.PageRanges
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.domain.pdf.SplitMode
import app.openscanner.core.domain.pdf.SplitPlan
import app.openscanner.core.domain.pdf.SplitPlanner
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The ways a PDF can be split, as the screen offers them. */
enum class SplitChoice { RANGES, EVERY, BOOKMARKS, SIZE }

/** What the split screen shows. The numbers are the text the person typed, kept as text until they are read. */
data class SplitUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val pageCount: Int = 0,
    val choice: SplitChoice = SplitChoice.RANGES,
    val rangesText: String = "",
    val everyText: String = "",
    val targetMbText: String = "",
    /** How many parts the current choice makes, once known. Null for the size mode, which needs each page measured first. */
    val previewParts: Int? = null,
    /** The pages of each part, in order, once the current choice makes them: the desk highlights each part in its own colour. */
    val pageParts: List<List<Int>>? = null,
    /** The pages (from zero) that no part names, so the split leaves them out; the screen says so (DF1-005). */
    val leftOutPages: List<Int> = emptyList(),
    val busy: Boolean = false,
    /** Pages written so far in the split, out of [progressTotal] (both zero until the write has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    /** True when the split itself failed: the original is unchanged, and the screen offers Try again. */
    val failedWrite: Boolean = false,
    val oversizedPages: List<Int> = emptyList(),
    val resultDocumentIds: List<String> = emptyList(),
)

sealed interface SplitAction {
    /** Stops the split that is writing (A6b-020). */
    data object Stop : SplitAction

    data class Unlock(val password: String) : SplitAction

    data class Choose(val choice: SplitChoice) : SplitAction

    data class SetRanges(val text: String) : SplitAction

    data class SetEvery(val text: String) : SplitAction

    data class SetTargetMb(val text: String) : SplitAction

    data object Split : SplitAction

    data object DismissMessage : SplitAction
}

/** Splits one PDF document into new documents (FR-PDF-003): by page ranges, every N pages, by target size, or by bookmarks. */
@AssistedInject
class SplitViewModel(
    @Assisted private val documentId: DocumentId,
    private val tools: PdfToolApi,
    /** The page pictures the desk shows, drawn the way the viewer draws them (DF1-006). */
    private val thumbnails: PageThumbnails,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(SplitViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): SplitViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("SplitViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): SplitViewModel
    }

    private val screen = MutableStateFlow(SplitUiState())

    /** The write running now, so Stop can cancel it. */
    private var writing: Job? = null
    val state: StateFlow<SplitUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null

    init {
        open(password = null)
    }

    fun onAction(action: SplitAction) {
        when (action) {
            is SplitAction.Unlock -> {
                open(action.password)
            }

            is SplitAction.Choose -> {
                edited { it.copy(choice = action.choice, errorKey = null, previewParts = null) }
                refreshPreview()
            }

            is SplitAction.SetRanges -> {
                edited { it.copy(rangesText = action.text) }
                refreshPreview()
            }

            is SplitAction.SetEvery -> {
                edited { it.copy(everyText = action.text) }
                refreshPreview()
            }

            is SplitAction.SetTargetMb -> {
                edited { it.copy(targetMbText = action.text) }
            }

            SplitAction.Split -> {
                split()
            }

            SplitAction.Stop -> {
                stop()
            }

            SplitAction.DismissMessage -> {
                screen.update { it.copy(errorKey = null) }
            }
        }
    }

    /** Changes the split's choice or text. An earlier split's documents are out of date once it changes, so their Done card goes. */
    private fun edited(change: (SplitUiState) -> SplitUiState) {
        screen.update { change(it).copy(resultDocumentIds = emptyList(), oversizedPages = emptyList()) }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("SplitViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    screen.update {
                        it.copy(
                            title = result.opened.title,
                            status = OrganizeStatus.READY,
                            pageCount = result.opened.info.pageCount,
                        )
                    }
                    refreshPreview()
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

    /** Counts the parts of the current choice, so the screen can say "5 parts" before anything is written. */
    private fun refreshPreview() {
        val document = opened ?: return
        val current = screen.value
        if (current.choice == SplitChoice.SIZE) {
            screen.update { it.copy(previewParts = null, pageParts = null, leftOutPages = emptyList()) }
            return
        }
        viewModelScope.launchSafely("SplitViewModel.refreshPreview") {
            val plan = SplitPlanner.plan(modeOf(current), document.info) { error("a preview never measures pages") }
            val parts = (plan as? SplitPlan.Parts)?.parts?.size
            // An empty field is not yet wrong: the preview says nothing until something is typed, rather than greeting the person
            // with "That page range does not fit" on a field they have not touched.
            val reason = (plan as? SplitPlan.Invalid)?.reasonKey?.takeUnless { it == PageRanges.REASON_EMPTY }
            val pageParts = (plan as? SplitPlan.Parts)?.parts
            // The pages no part names are left out of the split, so the screen names them (DF1-005).
            val covered = pageParts.orEmpty().flatten().toSet()
            val leftOut = if (pageParts == null) emptyList() else (0 until document.info.pageCount).filter { it !in covered }
            screen.update { it.copy(previewParts = parts, pageParts = pageParts, leftOutPages = leftOut, errorKey = reason) }
        }
    }

    /** The picture of page [pageIndex] (from zero) at [widthPx] wide, or null when it has none. Call it off the main thread. */
    suspend fun pagePicture(pageIndex: Int, widthPx: Int): String? {
        val document = opened ?: return null
        return thumbnails.picture(documentId, document.password, pageIndex, widthPx)
    }

    private fun split() {
        val document = opened ?: return
        val current = screen.value
        if (current.status != OrganizeStatus.READY || current.busy) return
        val mode = modeOf(current)
        screen.update {
            it.copy(
                busy = true,
                errorKey = null,
                failedWrite = false,
                progressDone = 0,
                progressTotal = 0,
                resultDocumentIds = emptyList(),
                oversizedPages = emptyList(),
            )
        }
        writing = viewModelScope.launchSafely("SplitViewModel.split") {
            val result = try {
                tools.split(documentId, document.password, document.info, mode) { done, total ->
                    screen.update { it.copy(progressDone = done, progressTotal = total) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A split that throws has failed: the screen says so and is not left busy with no message (R4).
                null
            }
            if (result == null) {
                screen.update { it.copy(busy = false, errorKey = PdfToolActions.REASON_WRITE, failedWrite = true) }
                return@launchSafely
            }
            result.onSuccess { outcome ->
                screen.update {
                    it.copy(
                        busy = false,
                        resultDocumentIds = outcome.documents.map { document -> document.id.value },
                        oversizedPages = outcome.oversizedPages,
                    )
                }
            }.onFailure { error ->
                screen.update { it.copy(busy = false, errorKey = error.messageKey, failedWrite = true) }
            }
        }
    }

    /**
     * Stops the split that is writing. The parts are cancelled and the screen says nothing was changed; a part already adopted is kept
     * once A6b-030 lands (the adoption is then non-cancellable).
     */
    private fun stop() {
        val job = writing ?: return
        writing = null
        job.cancel()
        screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED, failedWrite = false) }
    }

    companion object {
        /** The split mode the current choice and text describe. A text that is not a number becomes a mode the planner refuses. */
        fun modeOf(state: SplitUiState): SplitMode = when (state.choice) {
            SplitChoice.RANGES -> SplitMode.Ranges(state.rangesText)
            SplitChoice.EVERY -> SplitMode.EveryPages(state.everyText.trim().toIntOrNull() ?: 0)
            SplitChoice.BOOKMARKS -> SplitMode.ByBookmarks
            SplitChoice.SIZE -> SplitMode.ToTargetSize(targetBytesOf(state.targetMbText))
        }

        /** Megabytes as typed, to bytes. Zero when the text is not a positive number, which the planner then refuses. */
        fun targetBytesOf(megabytes: String): Long {
            val value = megabytes.trim().replace(',', '.').toDoubleOrNull() ?: return 0L
            if (value <= 0.0 || value > MAX_MEGABYTES) return 0L
            return (value * BYTES_PER_MEGABYTE).toLong()
        }

        /**
         * The pages as the person reads them, from one: consecutive pages join as a range, so [2, 3, 4, 6] reads "2-4, 6". Pure, so
         * it is tested on the JVM.
         */
        fun pageRunsText(pagesFromZero: List<Int>): String {
            val numbers = pagesFromZero.map { it + 1 }.sorted()
            val runs = ArrayList<String>()
            var start = 0
            for (i in numbers.indices) {
                val endsRun = i == numbers.lastIndex || numbers[i + 1] != numbers[i] + 1
                if (endsRun) {
                    runs += if (start == i) "${numbers[start]}" else "${numbers[start]}-${numbers[i]}"
                    start = i + 1
                }
            }
            return runs.joinToString(", ")
        }

        const val BYTES_PER_MEGABYTE = 1_048_576.0
        const val MAX_MEGABYTES = 2_000.0
    }
}
