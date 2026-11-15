// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.pdfcopy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.MakePdfCopy
import app.openscanner.core.domain.export.pagesNotDrawn
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.ToolDescriptor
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

/** Where the PDF copy step stands. */
data class PdfCopyUiState(
    /** The scan's title and page count, once read; null while loading. */
    val title: String? = null,
    val pageCount: Int = 0,
    /** The tool's name, as its module's string resource; 0 when the tool is unknown. */
    val toolLabelRes: Int = 0,
    val working: Boolean = false,
    val failed: Boolean = false,
    /** True when the scan is gone (put in Trash on another screen, say). */
    val gone: Boolean = false,
    /** True when the scan could not be read from the library at all (a failed read, not a missing scan); "Try again" reads it again. */
    val loadFailed: Boolean = false,
    /** The tool's screen on the copy, once the copy exists. The screen opens it in place of this one. */
    val next: NavKey? = null,
    /**
     * When the copy this scan already has was made (epoch milliseconds), while the scan is unchanged since: the tool uses that copy and
     * no new one is made (A14-007). Null when there is no current copy.
     */
    val reusedCopyMadeAt: Long? = null,
    /**
     * The pages the export could not draw (1-based), when that is why the copy was not made: the step names them, so the person
     * knows what to fix, rather than a generic reason (A4c-010).
     */
    val pagesNotDrawn: List<Int> = emptyList(),
)

/**
 * The PDF copy step (critique 2026-10-26, P0): asks, makes the copy with [MakePdfCopy], then names the tool's screen on the copy.
 * The tool comes from the route: a "Do more" action ([PdfCopyRoute.actionId]) or a Tools hub tool ([PdfCopyRoute.toolId]).
 */
@AssistedInject
class PdfCopyViewModel(
    @Assisted private val route: PdfCopyRoute,
    private val documents: DocumentRepository,
    private val makePdfCopy: MakePdfCopy,
    private val actions: Set<DocumentAction>,
    private val tools: Set<ToolDescriptor>,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PdfCopyViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PdfCopyViewModel =
            create(extras.get(ROUTE) ?: error("PdfCopyViewModel needs $ROUTE"))

        fun create(@Assisted route: PdfCopyRoute): PdfCopyViewModel
    }

    companion object {
        val ROUTE: CreationExtras.Key<PdfCopyRoute> = object : CreationExtras.Key<PdfCopyRoute> {}
        private const val TAG = "PdfCopyViewModel"
    }

    private val action = route.actionId?.let { id -> actions.firstOrNull { it.id == id } }
    private val tool = route.toolId?.let { id -> tools.firstOrNull { it.id == id } }

    private val state = MutableStateFlow(PdfCopyUiState(toolLabelRes = action?.labelRes ?: tool?.titleRes ?: 0))
    val uiState: StateFlow<PdfCopyUiState> = state

    init {
        load()
    }

    /** Reads the scan and the copy it has. A read that throws says so, rather than leaving the step blank with nothing to press. */
    fun retryLoad() {
        state.update { it.copy(loadFailed = false) }
        load()
    }

    private fun load() {
        viewModelScope.launchSafely("PdfCopyViewModel.load") {
            val scanId = DocumentId(route.documentId)
            val loaded = try {
                // The copy the scan already has, when it is still current, is named on the step, so the person knows it is used.
                documents.document(scanId) to documents.pdfCopyOf(scanId)?.takeIf { it.isCurrent }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w(TAG, "scan read failed (${failure::class.simpleName})")
                state.update { it.copy(loadFailed = true) }
                return@launchSafely
            }
            val (scan, current) = loaded
            state.update {
                if (scan == null) {
                    it.copy(gone = true)
                } else {
                    it.copy(
                        title = scan.title,
                        pageCount = scan.pageCount,
                        reusedCopyMadeAt = current?.builtFromScanAt?.toEpochMilliseconds(),
                    )
                }
            }
        }
    }

    /** Makes the copy, titled [copyTitle], and then names the tool's screen on it. */
    fun makeCopy(copyTitle: String) {
        if (state.value.working) return
        // A route that names no tool or action has nowhere to open the copy. It is said so before a copy is made: a copy made here
        // would be left in the library, and "Try again" would make another one each time.
        if (action == null && tool == null) {
            state.update { it.copy(failed = true) }
            return
        }
        state.update { it.copy(working = true, failed = false, pagesNotDrawn = emptyList()) }
        viewModelScope.launchSafely("PdfCopyViewModel.makeCopy") {
            val scanId = DocumentId(route.documentId)
            var notDrawn: List<Int> = emptyList()
            // A current copy of the scan is used as it is. Each PDF tool used to add another copy of the same pages to the library (A14-007).
            val copy = try {
                documents.pdfCopyOf(scanId)?.takeIf { it.isCurrent }?.document ?: makePdfCopy.copyOf(scanId, copyTitle).let { made ->
                    notDrawn = made.errorOrNull()?.pagesNotDrawn.orEmpty()
                    made.getOrNull()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A copy that throws is a copy that was not made: the step says so, and the app is not ended from this scope.
                OsLog.w(TAG, "pdf copy failed (${failure::class.simpleName})")
                null
            }
            val next = copy?.let { pdf -> action?.destination(pdf) ?: tool?.routeFor(pdf.id.value) }
            state.update {
                if (next == null) {
                    it.copy(working = false, failed = true, pagesNotDrawn = notDrawn)
                } else {
                    it.copy(working = false, next = next)
                }
            }
        }
    }
}
