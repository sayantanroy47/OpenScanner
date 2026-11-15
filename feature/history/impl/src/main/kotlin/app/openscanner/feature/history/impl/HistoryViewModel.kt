// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File

/** What the History screen shows for the selected version. */
sealed interface HistoryPreview {
    /** Nothing selected, or the preview is still being made. */
    data object None : HistoryPreview

    /** The first page of a PDF version, drawn to a JPEG. */
    class Page(val jpeg: ByteArray, val widthPx: Int, val heightPx: Int) : HistoryPreview {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Page) return false
            return jpeg.contentEquals(other.jpeg) && widthPx == other.widthPx && heightPx == other.heightPx
        }

        override fun hashCode(): Int {
            var result = jpeg.contentHashCode()
            result = 31 * result + widthPx
            result = 31 * result + heightPx
            return result
        }
    }

    /** A scan version: how many pages its page list held. */
    data class Pages(val count: Int) : HistoryPreview

    /** The version has no file, or the file cannot be shown. */
    data object Unavailable : HistoryPreview
}

/** A short result of the last action, which the screen words. */
enum class HistoryMessage {
    RESTORED,
    RESTORE_FAILED,
    DELETED,
    DELETE_FAILED,
    UNDONE,
    UNDO_FAILED,
}

/**
 * What the History screen shows. [restoredToken] changes on each successful restore, so the screen offers its Undo once per restore.
 */
data class HistoryUiState(
    val documentId: DocumentId,
    val title: String = "",
    val loading: Boolean = true,
    val missing: Boolean = false,
    /** The document could not be read this time (a failure, not a document that is gone); the screen offers to try again. */
    val readFailed: Boolean = false,
    val versions: List<VersionRecord> = emptyList(),
    val storageBytes: Long = 0L,
    val selectedId: String? = null,
    val preview: HistoryPreview = HistoryPreview.None,
    val confirmingDelete: Boolean = false,
    val message: HistoryMessage? = null,
    val restoredToken: Long? = null,
)

/** What the person can ask the History screen to do. */
sealed interface HistoryAction {
    data class Select(val versionId: String) : HistoryAction

    /** Makes the version the document's current state. Applied at once; undone by [UndoRestore]. */
    data class Restore(val versionId: String) : HistoryAction

    data object UndoRestore : HistoryAction

    /** Reads the document and its versions again, after a read that failed. */
    data object Retry : HistoryAction

    /** Asks for confirmation before a version is deleted for good. */
    data object AskDelete : HistoryAction

    data object CancelDelete : HistoryAction

    data class ConfirmDelete(val versionId: String) : HistoryAction
}

/**
 * The page count of a scan document's saved page list (its manifest JSON): the length of the array under `pages`. Null when the text
 * is not JSON, is not an object, or has no `pages` array.
 */
internal fun manifestPageCount(json: String): Int? {
    val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
    val pages = root["pages"] as? JsonArray ?: return null
    return pages.size
}

/**
 * The version history of one document (FR-LIB-012, phase 5.5): the saved versions, newest first, with a preview of the selected one,
 * restore (applied at once, with an Undo), and deletion (asked first).
 *
 * The ViewModel holds what the person has selected and what has been done; the versions are [DocumentVersions]' work, and the PDF
 * page count and preview are the editor's and the rasterizer's.
 */
@AssistedInject
class HistoryViewModel(
    @Assisted private val documentId: DocumentId,
    private val documents: HistoryDocuments,
    private val versions: DocumentVersions,
    private val editor: PdfEditor,
    private val rasterizer: DocumentRasterizer,
    private val dispatchers: AppDispatchers,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(HistoryViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): HistoryViewModel = create(
            extras.get(DOCUMENT_ID) ?: error("HistoryViewModel needs $DOCUMENT_ID"),
        )

        fun create(@Assisted documentId: DocumentId): HistoryViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** The preview of a PDF version: its first page, at screen-preview resolution. */
        private const val PREVIEW_DPI = 96
        private const val PREVIEW_MAX_EDGE_PX = 1024
    }

    private val _state = MutableStateFlow(HistoryUiState(documentId = documentId))
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    /** The version that holds the state from before the last restore. Null when there is nothing to undo. */
    private var undoTarget: String? = null

    init {
        viewModelScope.launchSafely("history.load") { load() }
    }

    fun onAction(action: HistoryAction) {
        when (action) {
            is HistoryAction.Select -> select(action.versionId)
            is HistoryAction.Restore -> restore(action.versionId)
            HistoryAction.UndoRestore -> undoRestore()
            HistoryAction.Retry -> retry()
            HistoryAction.AskDelete -> _state.update { it.copy(confirmingDelete = true) }
            HistoryAction.CancelDelete -> _state.update { it.copy(confirmingDelete = false) }
            is HistoryAction.ConfirmDelete -> deleteVersion(action.versionId)
        }
    }

    /**
     * Runs one read or write against the library's stores. A failure is not the app's to end on (A9c-X03): it comes back as null, and a
     * cancellation is rethrown so a superseded run stops at once.
     */
    private suspend fun <T> store(block: suspend () -> T): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        null
    }

    /**
     * Reads the document, then its versions. A document that is not there is missing; a read that throws is a failure the screen can
     * retry, so a transient fault is not reported as a document that is gone (A9c-X03).
     */
    private suspend fun load() {
        var failed = false
        val document = try {
            documents.document(documentId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            failed = true
            null
        }
        if (document == null) {
            _state.update { it.copy(loading = false, missing = !failed, readFailed = failed) }
            return
        }
        _state.update { it.copy(title = document.title) }
        reload()
        _state.update { it.copy(loading = false) }
    }

    private fun retry() {
        _state.update { it.copy(loading = true, readFailed = false) }
        viewModelScope.launchSafely("history.retry") { load() }
    }

    /**
     * Reads the versions and their storage cost again. A selection whose version is gone is cleared, with its preview. When the versions
     * cannot be read, the list on screen stays as it was.
     */
    private suspend fun reload() {
        val listed = store { versions.list(documentId.value) } ?: return
        val bytes = store { versions.storageCost(documentId.value) } ?: 0L
        _state.update { state ->
            val selected = state.selectedId?.takeIf { id -> listed.any { it.id == id } }
            state.copy(
                versions = listed,
                storageBytes = bytes,
                selectedId = selected,
                preview = if (selected == null) HistoryPreview.None else state.preview,
                confirmingDelete = state.confirmingDelete && selected != null,
            )
        }
    }

    /** The preview of the version on screen. A newer selection cancels it, so a quick run of taps renders only the last one (library-organise #21). */
    private var previewJob: Job? = null

    private fun select(versionId: String) {
        val version = _state.value.versions.firstOrNull { it.id == versionId } ?: return
        _state.update { it.copy(selectedId = versionId, preview = HistoryPreview.None, confirmingDelete = false) }
        previewJob?.cancel()
        previewJob = viewModelScope.launchSafely("history.preview") {
            val preview = previewOf(version)
            _state.update { if (it.selectedId == versionId) it.copy(preview = preview) else it }
        }
    }

    private suspend fun previewOf(version: VersionRecord): HistoryPreview = when (version.kind) {
        DocumentVersions.KIND_PDF -> pdfPreview(version.id)
        DocumentVersions.KIND_MANIFEST -> manifestPreview(version.id)
        else -> HistoryPreview.Unavailable
    }

    /** A PDF that cannot be drawn (damaged, or the renderer refused it) is shown as unavailable, not as a crash (A9c-X03). */
    private suspend fun pdfPreview(versionId: String): HistoryPreview {
        val file = store { versions.fileOf(versionId) } ?: return HistoryPreview.Unavailable
        val page = store { rasterizer.render(file, 0, dpi = PREVIEW_DPI, maxLongEdgePx = PREVIEW_MAX_EDGE_PX) }
            ?: return HistoryPreview.Unavailable
        return HistoryPreview.Page(page.jpeg, page.widthPx, page.heightPx)
    }

    /** A page list is small text, but it is still a file read, so it is done off the main thread. */
    private suspend fun manifestPreview(versionId: String): HistoryPreview {
        val file = store { versions.fileOf(versionId) } ?: return HistoryPreview.Unavailable
        val text = withContext(dispatchers.io) { runCatching { file.readText() }.getOrNull() } ?: return HistoryPreview.Unavailable
        val count = manifestPageCount(text) ?: return HistoryPreview.Unavailable
        return HistoryPreview.Pages(count)
    }

    private fun restore(versionId: String) {
        viewModelScope.launchSafely("history.restore") {
            // The versions before the restore are read first, so the restore version it adds can be told apart; a failed read refuses the
            // restore rather than guessing which version is new.
            val before = store { versions.list(documentId.value).map { it.id }.toSet() }
            val restored = before != null && store { versions.restore(documentId.value, versionId) { file -> pageCountOf(file) } } == true
            if (before == null || !restored) {
                _state.update { it.copy(message = HistoryMessage.RESTORE_FAILED) }
                return@launchSafely
            }
            // The restore kept the state it replaced as a new restore version; that version is what Undo brings back.
            undoTarget = store { versions.list(documentId.value) }
                ?.firstOrNull { it.tool == DocumentVersions.TOOL_RESTORE && it.id !in before }
                ?.id
            reload()
            _state.update {
                it.copy(message = HistoryMessage.RESTORED, restoredToken = (it.restoredToken ?: 0L) + 1L)
            }
        }
    }

    private fun undoRestore() {
        val target = undoTarget ?: return
        undoTarget = null
        viewModelScope.launchSafely("history.undoRestore") {
            val undone = store { versions.restore(documentId.value, target) { file -> pageCountOf(file) } } == true
            reload()
            _state.update { it.copy(message = if (undone) HistoryMessage.UNDONE else HistoryMessage.UNDO_FAILED) }
        }
    }

    private fun deleteVersion(versionId: String) {
        // The confirm sheet goes in the same change that starts the delete, so a second tap cannot ask twice.
        _state.update { it.copy(confirmingDelete = false) }
        viewModelScope.launchSafely("history.delete") {
            store { versions.delete(versionId) }
            val gone = store { versions.list(documentId.value).none { it.id == versionId } } == true
            reload()
            _state.update {
                it.copy(
                    confirmingDelete = false,
                    message = if (gone) HistoryMessage.DELETED else HistoryMessage.DELETE_FAILED,
                )
            }
        }
    }

    /** The page count of a PDF file, read by the editor; null when it cannot be opened. */
    private suspend fun pageCountOf(file: File): Int? = store {
        (editor.inspect(file.absolutePath, null) as? PdfOpenResult.Opened)?.info?.pageCount
    }
}
