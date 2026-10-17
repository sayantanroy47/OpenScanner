// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document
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

/** What the Tools hub shows. The sections are every working tool, grouped; the screen filters them by [query]. */
data class ToolsUiState(
    val query: String = "",
    val sections: List<ToolSection> = emptyList(),
    val recommended: List<ToolDescriptor> = emptyList(),
    val recent: List<ToolDescriptor> = emptyList(),
    /** The document tool waiting for the person to choose a document, or null when no choice is open. */
    val choosing: ToolDescriptor? = null,
    /** The library's documents, offered when [choosing] is set. */
    val documents: List<Document> = emptyList(),
    /** The screen a tool has asked to open. The screen opens it and then sends [ToolsAction.RouteConsumed]. */
    val route: NavKey? = null,
)

/** Everything the Tools hub can ask for. */
sealed interface ToolsAction {
    data class Query(val text: String) : ToolsAction

    data class Open(val tool: ToolDescriptor) : ToolsAction

    data class ChooseDocument(val document: Document) : ToolsAction

    data object DismissChooser : ToolsAction

    data object RouteConsumed : ToolsAction
}

/**
 * The Tools hub's state (FR-LIB-009).
 *
 * The tools arrive as a multibinding from the graph, so a phase that adds a tool adds it here without this class changing.
 * Opening a tool records it in the Recent row. A tool that works on a document asks which one first, from the library.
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
                sections = ToolsCatalog.sectionsOf(tools),
                recommended = ToolsCatalog.recommendedOf(tools),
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
                is ToolsAction.Open -> open(action.tool)
                is ToolsAction.ChooseDocument -> chooseDocument(action.document)
                ToolsAction.DismissChooser -> state.update { it.copy(choosing = null, documents = emptyList()) }
                ToolsAction.RouteConsumed -> state.update { it.copy(route = null) }
            }
        }

        private fun open(tool: ToolDescriptor) {
            if (!tool.needsDocument) {
                requestRoute(tool, documentId = null)
                return
            }
            state.update { it.copy(choosing = tool, documents = emptyList()) }
            viewModelScope.launch {
                val live = libraryDocuments.live()
                state.update { current -> if (current.choosing == tool) current.copy(documents = live) else current }
            }
        }

        private fun chooseDocument(document: Document) {
            val tool = state.value.choosing ?: return
            requestRoute(tool, documentId = document.id.value)
        }

        /** Asks the screen to open [tool]'s route, and records the use. A tool with no route for this document opens nothing. */
        private fun requestRoute(tool: ToolDescriptor, documentId: String?) {
            val route = tool.routeFor(documentId) ?: return
            state.update { it.copy(route = route, choosing = null, documents = emptyList()) }
            viewModelScope.launch { recentTools.record(tool.id) }
        }
    }
