// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.pdfcopy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.MakePdfCopy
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    /** The tool's screen on the copy, once the copy exists. The screen opens it in place of this one. */
    val next: NavKey? = null,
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
    }

    private val action = route.actionId?.let { id -> actions.firstOrNull { it.id == id } }
    private val tool = route.toolId?.let { id -> tools.firstOrNull { it.id == id } }

    private val state = MutableStateFlow(PdfCopyUiState(toolLabelRes = action?.labelRes ?: tool?.titleRes ?: 0))
    val uiState: StateFlow<PdfCopyUiState> = state

    init {
        viewModelScope.launch {
            val scan = documents.document(DocumentId(route.documentId))
            state.update {
                if (scan == null) it.copy(gone = true) else it.copy(title = scan.title, pageCount = scan.pageCount)
            }
        }
    }

    /** Makes the copy, titled [copyTitle], and then names the tool's screen on it. */
    fun makeCopy(copyTitle: String) {
        if (state.value.working) return
        state.update { it.copy(working = true, failed = false) }
        viewModelScope.launch {
            val copy = makePdfCopy.copyOf(DocumentId(route.documentId), copyTitle).getOrNull()
            val next = copy?.let { pdf -> action?.destination(pdf) ?: tool?.routeFor(pdf.id.value) }
            state.update { if (next == null) it.copy(working = false, failed = true) else it.copy(working = false, next = next) }
        }
    }
}
