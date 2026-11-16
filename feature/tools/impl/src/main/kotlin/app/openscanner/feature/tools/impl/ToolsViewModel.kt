// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.OsLog
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.ToolDescriptor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the Tools screens show (R.6). [jobs] are the six jobs that start from nothing; [sections] are the six groups of every listed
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
    /** True while the library's documents for [choosing] are still being read. */
    val loadingDocuments: Boolean = false,
    /**
     * True when the library could not be read for [choosing]. The chooser then says so and offers a retry, rather than reading as an
     * empty library (A12b-D03).
     */
    val documentsFailed: Boolean = false,
    /** The screen a tool has asked to open. The screen opens it and then sends [ToolsAction.RouteConsumed]. */
    val route: NavKey? = null,
    /**
     * The document an All tools sheet was opened from, once it is read. A tool that does not apply to it (its [ToolDescriptor.appliesTo]
     * is false) is not listed for it (A12c-405). Null when the sheet has no document.
     */
    val forDocument: Document? = null,
)

/** Everything the Tools screens can ask for. */
sealed interface ToolsAction {
    data class Query(val text: String) : ToolsAction

    /**
     * Opens [tool]. A tool that needs a document opens on [documentId] when one is given (the "All tools" sheet of a document does
     * this); otherwise the person chooses the document first.
     */
    data class Open(val tool: ToolDescriptor, val documentId: String? = null) : ToolsAction

    /** The All tools sheet was opened from [documentId]: the tools that do not apply to that document are not listed (A12c-405). */
    data class ForDocument(val documentId: String) : ToolsAction

    data class ChooseDocument(val document: Document) : ToolsAction

    data object DismissChooser : ToolsAction

    /** Reads the library again for the open chooser, after it could not be read. */
    data object RetryChooser : ToolsAction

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
            guarded("the recent tools failed to load") {
                recentTools.observe().collect { ids ->
                    state.update { it.copy(recent = ToolsCatalog.recentOf(ids, tools)) }
                }
            }
        }

        /**
         * Runs [work] on the view model's scope. A store that throws is logged, and [onFailure] lets the screen fall back to what it can
         * still do; an exception must not leave this scope and end the app (A12d-006).
         */
        private fun guarded(tag: String, onFailure: () -> Unit = {}, work: suspend () -> Unit) {
            viewModelScope.launch {
                try {
                    work()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    OsLog.e("Tools", tag, failure)
                    onFailure()
                }
            }
        }

        fun onAction(action: ToolsAction) {
            when (action) {
                is ToolsAction.Query -> state.update { it.copy(query = action.text) }

                is ToolsAction.Open -> open(action.tool, action.documentId)

                is ToolsAction.ForDocument -> viewDocument(action.documentId)

                is ToolsAction.ChooseDocument -> chooseDocument(action.document)

                ToolsAction.DismissChooser -> state.update {
                    it.copy(choosing = null, documents = emptyList(), loadingDocuments = false, documentsFailed = false)
                }

                ToolsAction.RetryChooser -> state.value.choosing?.let { showChooser(it) }

                ToolsAction.RouteConsumed -> state.update { it.copy(route = null) }
            }
        }

        private fun viewDocument(documentId: String) {
            guarded("the document of the tools sheet failed to load") {
                val document = libraryDocuments.document(documentId)
                state.update { it.copy(forDocument = document) }
            }
        }

        private fun open(tool: ToolDescriptor, documentId: String?) {
            // A tool that opens on a document when one is given (takesOptionalDocument) is opened on the one the person is looking at,
            // so it does not open an empty picker (A12c-404). Any other tool that needs no document opens as it is.
            val onDocument = tool.needsDocument || (tool.takesOptionalDocument && documentId != null)
            if (!onDocument) {
                requestRoute(tool, route = tool.routeFor(null))
                return
            }
            if (documentId != null) {
                // A library that cannot be read is no document: the tool then asks for one from the chooser, as it does when none was given.
                guarded("opening the tool on its document failed", onFailure = { showChooserOrOwnPicker(tool) }) {
                    val document = libraryDocuments.document(documentId)
                    when {
                        // An unknown document is the tool screen's to explain; a tool that needs none opens without one.
                        document == null -> requestRoute(tool, tool.routeFor(documentId.takeIf { tool.needsDocument }))

                        // A PDF-only tool named for a scan asks for a PDF instead of opening on a document it cannot read. A tool
                        // that needs no document opens its own picker instead.
                        tool.pdfOnly && document.kind != DocumentKind.PDF -> showChooserOrOwnPicker(tool)

                        // A tool that does not apply to this document (a check for a document with no record) offers the documents it does.
                        !tool.appliesTo(document) -> showChooserOrOwnPicker(tool)

                        else -> requestRoute(tool, routeOn(tool, document))
                    }
                }
                return
            }
            showChooser(tool)
        }

        /** The document chooser for a tool that needs a document; a tool that needs none opens its own picker, with no document. */
        private fun showChooserOrOwnPicker(tool: ToolDescriptor) {
            if (tool.needsDocument) showChooser(tool) else requestRoute(tool, tool.routeFor(null))
        }

        private fun showChooser(tool: ToolDescriptor) {
            state.update { it.copy(choosing = tool, documents = emptyList(), loadingDocuments = true, documentsFailed = false) }
            // A library that cannot be listed stops spinning and says so, with a retry, so it is never read as an empty library (A12b-D03).
            val failed = {
                state.update { current ->
                    if (current.choosing == tool) current.copy(loadingDocuments = false, documentsFailed = true) else current
                }
            }
            guarded("listing the documents for a tool failed", onFailure = failed) {
                val live = libraryDocuments.live().filter { (!tool.pdfOnly || it.kind == DocumentKind.PDF) && tool.appliesTo(it) }
                state.update { current ->
                    if (current.choosing == tool) current.copy(documents = live, loadingDocuments = false) else current
                }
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
            state.update { it.copy(route = route, choosing = null, documents = emptyList(), loadingDocuments = false) }
            guarded("recording the tool as recent failed") { recentTools.record(tool.id) }
        }
    }
