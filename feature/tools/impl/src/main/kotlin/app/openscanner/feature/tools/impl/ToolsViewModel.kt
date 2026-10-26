// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.ToolDescriptor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the Tools screens show (R.6). [jobs] are the five jobs that start from nothing; [sections] are the six groups of every listed
 * tool; [advanced] are the tools that live inside another tool. The screens filter by [query].
 */
data class ToolsUiState(
    val query: String = "",
    val jobs: List<ToolDescriptor> = emptyList(),
    val sections: List<ToolSection> = emptyList(),
    val advanced: List<ToolDescriptor> = emptyList(),
    /** Every tool the search can find, in [ToolsCatalog.searchable] order. */
    val everything: List<ToolDescriptor> = emptyList(),
    val recent: List<ToolDescriptor> = emptyList(),
    /** The document tool waiting for the person to choose a document, or null when no choice is open. */
    val choosing: ToolDescriptor? = null,
    /** The library's documents, offered when [choosing] is set. */
    val documents: List<Document> = emptyList(),
    /** The screen a tool has asked to open. The screen opens it and then sends [ToolsAction.RouteConsumed]. */
    val route: NavKey? = null,
)

/** Everything the Tools screens can ask for. */
sealed interface ToolsAction {
    data class Query(val text: String) : ToolsAction

    /**
     * Opens [tool]. A tool that needs a document opens on [documentId] when one is given (the "All tools" sheet of a document does
     * this); otherwise the person chooses the document first.
     */
    data class Open(val tool: ToolDescriptor, val documentId: String? = null) : ToolsAction

    data class ChooseDocument(val document: Document) : ToolsAction

    data object DismissChooser : ToolsAction

    data object RouteConsumed : ToolsAction
}

/**
 * The Tools screens' state (FR-LIB-009, R.6).
 *
 * The tools arrive as a multibinding from the graph, so a phase that adds a tool adds it here without this class changing.
 * Opening a tool records it in the Recent row. A tool that works on a document asks which one first, from the library, unless the
 * screen already has the document.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ToolsViewModel
    @Inject
    constructor(
        private val tools: Set<ToolDescriptor>,
        private val recentTools: RecentTools,
        private val libraryDocuments: ToolDocuments,
    ) : ViewModel() {
        private val state = MutableStateFlow(
            ToolsUiState(
                jobs = ToolsCatalog.jobsOf(tools),
                sections = ToolsCatalog.sectionsOf(tools),
                advanced = ToolsCatalog.advancedOf(tools),
                everything = ToolsCatalog.searchable(tools),
            ),
        )

        val uiState: StateFlow<ToolsUiState> = state.asStateFlow()

        init {
            viewModelScope.launch {
                recentTools.observe().collect { ids ->
                    state.update { it.copy(recent = ToolsCatalog.recentOf(ids, tools)) }
                }
            }
        }

        fun onAction(action: ToolsAction) {
            when (action) {
                is ToolsAction.Query -> state.update { it.copy(query = action.text) }
                is ToolsAction.Open -> open(action.tool, action.documentId)
                is ToolsAction.ChooseDocument -> chooseDocument(action.document)
                ToolsAction.DismissChooser -> state.update { it.copy(choosing = null, documents = emptyList()) }
                ToolsAction.RouteConsumed -> state.update { it.copy(route = null) }
            }
        }

        private fun open(tool: ToolDescriptor, documentId: String?) {
            if (!tool.needsDocument) {
                requestRoute(tool, route = tool.routeFor(null))
                return
            }
            if (documentId != null) {
                viewModelScope.launch {
                    val document = libraryDocuments.document(documentId)
                    when {
                        // An unknown document is the tool screen's to explain.
                        document == null -> requestRoute(tool, tool.routeFor(documentId))
                        // A PDF-only tool named for a scan asks for a PDF instead of opening on a document it cannot read.
                        tool.pdfOnly && document.kind != DocumentKind.PDF -> showChooser(tool)
                        else -> requestRoute(tool, routeOn(tool, document))
                    }
                }
                return
            }
            showChooser(tool)
        }

        private fun showChooser(tool: ToolDescriptor) {
            state.update { it.copy(choosing = tool, documents = emptyList()) }
            viewModelScope.launch {
                val live = libraryDocuments.live().filter { !tool.pdfOnly || it.kind == DocumentKind.PDF }
                state.update { current -> if (current.choosing == tool) current.copy(documents = live) else current }
            }
        }

        private fun chooseDocument(document: Document) {
            val tool = state.value.choosing ?: return
            requestRoute(tool, routeOn(tool, document))
        }

        /** Where [tool] opens for [document]: on the document itself, or, for a PDF tool on a scan, through the PDF copy step. */
        private fun routeOn(tool: ToolDescriptor, document: Document): NavKey? =
            if (tool.needsPdf && document.kind != DocumentKind.PDF) {
                PdfCopyRoute(documentId = document.id.value, toolId = tool.id)
            } else {
                tool.routeFor(document.id.value)
            }

        /** Asks the screen to open [route] for [tool], and records the use. A tool with no route opens nothing. */
        private fun requestRoute(tool: ToolDescriptor, route: NavKey?) {
            route ?: return
            state.update { it.copy(route = route, choosing = null, documents = emptyList()) }
            viewModelScope.launch { recentTools.record(tool.id) }
        }
    }
