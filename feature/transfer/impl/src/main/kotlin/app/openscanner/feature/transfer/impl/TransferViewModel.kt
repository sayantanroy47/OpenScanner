// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.lan.LanAddress
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the transfer screen shows. */
data class TransferUiState(
    /** False when the organisation or the build turned the tool off ([TransferPolicy]). */
    val allowed: Boolean = true,
    val loaded: Boolean = false,
    val query: String = "",
    /** The library's documents that match [query]. Sensitive documents are not offered: they wait behind the app lock. */
    val documents: List<Document> = emptyList(),
    val selected: Set<DocumentId> = emptySet(),
    /** The phone's Wi-Fi address now, or null with no Wi-Fi. */
    val wifi: LanAddress? = null,
    val phase: TransferPhase = TransferPhase.Idle,
    /** True while the chosen documents are being made into PDFs for the system share sheet. */
    val sharing: Boolean = false,
    /** Files ready for the share sheet; the screen opens it once and says so with [TransferAction.ShareOpened]. */
    val shareFiles: List<File>? = null,
    val shareFailed: Boolean = false,
)

/** What the person can do on the transfer screen. */
sealed interface TransferAction {
    data class Search(val query: String) : TransferAction

    data class Toggle(val id: DocumentId) : TransferAction

    /** Export the chosen documents and start the server. */
    data object Start : TransferAction

    /** Stop the server. Also what the screen sends when it stops being visible. */
    data object Stop : TransferAction

    /** Hand the chosen documents to the system share sheet (Quick Share and nearby sharing). */
    data object Share : TransferAction

    data object ShareOpened : TransferAction

    /** Back to choosing, after a session ended. */
    data object Dismiss : TransferAction
}

/**
 * "Send to a computer" (FR-SND-016): choose documents, start a local server on the Wi-Fi, show its address, PIN and QR code, and
 * stop it the moment the screen goes.
 *
 * The session itself is a [TransferController], which owns the server and the exported files. This ViewModel adds the library
 * list, the selection, the Wi-Fi watch (a Wi-Fi that drops or changes address ends the session) and the system share sheet for
 * phone-to-phone. The screen calls [TransferAction.Stop] on `ON_STOP` and on dispose, and [onCleared] stops it again, so no path
 * leaves a server running.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class TransferViewModel(
    private val context: Context,
    repository: DocumentRepository,
    exportDocument: ExportDocument,
    auditLog: EgressAuditLog,
    private val dispatchers: AppDispatchers,
    policy: TransferPolicy,
    debugLoopback: TransferDebugLoopback,
) : ViewModel() {
    private val allowed = runCatching { policy.allowed() }.getOrDefault(false)
    private val files = ExportedTransferFiles(context, repository, exportDocument)

    private val exportRoot = File(context.cacheDir, EXPORT_FOLDER)
    private val shareRoot = File(exportRoot, SHARE_FOLDER)

    private val controller = TransferController(
        files = files,
        servers = LanTransferServers(context, auditLog, debugLoopback),
        workRoot = File(exportRoot, SESSION_FOLDER),
        scope = viewModelScope,
        io = dispatchers.io,
    )

    private val query = MutableStateFlow("")
    private val selected = MutableStateFlow<Set<DocumentId>>(emptySet())
    private val wifi = MutableStateFlow<LanAddress?>(null)
    private val share = MutableStateFlow(ShareState())

    private data class ShareState(val busy: Boolean = false, val files: List<File>? = null, val failed: Boolean = false)

    private val library = repository.observeLive()
        .catch { failure ->
            OsLog.w(TAG, "Library unavailable: ${failure.javaClass.simpleName}")
            emit(emptyList())
        }

    private val listing = combine(library, query, selected) { documents, text, chosen ->
        val offered = documents.filter { !it.sensitive && !it.isTrashed && it.pageCount > 0 }
        Listing(
            documents = offered.filter { text.isBlank() || it.title.contains(text.trim(), ignoreCase = true) },
            query = text,
            // A document that left the library (trashed elsewhere) leaves the selection too.
            selected = chosen.filterTo(LinkedHashSet()) { id -> offered.any { it.id == id } },
        )
    }

    private data class Listing(val documents: List<Document>, val query: String, val selected: Set<DocumentId>)

    val state: StateFlow<TransferUiState> = combine(listing, wifi, controller.phase, share) { list, address, phase, sharing ->
        TransferUiState(
            allowed = allowed,
            loaded = true,
            query = list.query,
            documents = list.documents,
            selected = list.selected,
            wifi = address,
            phase = phase,
            sharing = sharing.busy,
            shareFiles = sharing.files,
            shareFailed = sharing.failed,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = TransferUiState(allowed = allowed),
    )

    init {
        if (allowed) {
            viewModelScope.launch {
                WifiWatcher(context).addresses()
                    .onEach { address ->
                        wifi.value = address
                        controller.onWifi(address)
                    }
                    .catch { failure -> OsLog.w(TAG, "Wi-Fi watch failed: ${failure.javaClass.simpleName}") }
                    .collect {}
            }
        }
    }

    fun onAction(action: TransferAction) {
        when (action) {
            is TransferAction.Search -> query.value = action.query

            is TransferAction.Toggle -> {
                if (controller.isActive) return
                val current = selected.value
                selected.value = if (action.id in current) current - action.id else current + action.id
            }

            TransferAction.Start -> {
                if (!allowed) return
                controller.start(wifi.value, chosenInOrder())
            }

            TransferAction.Stop -> controller.stop()

            TransferAction.Share -> share()

            TransferAction.ShareOpened -> share.value = share.value.copy(files = null)

            TransferAction.Dismiss -> {
                controller.dismiss()
                share.value = share.value.copy(failed = false)
            }
        }
    }

    /** The chosen documents in the order the list shows them, so the computer's list matches the phone's. */
    private fun chosenInOrder(): List<DocumentId> {
        val chosen = state.value.selected
        return state.value.documents.map { it.id }.filter { it in chosen }
    }

    private fun share() {
        if (share.value.busy || controller.isActive) return
        val ids = chosenInOrder()
        if (ids.isEmpty()) return
        share.value = ShareState(busy = true)
        viewModelScope.launch {
            val made = try {
                withContext(dispatchers.io) {
                    // The share sheet reads the files after this screen has stopped, so they cannot be deleted on stop. They stay in
                    // the export cache, like the share sheet's own named copies, and the next share replaces them.
                    shareRoot.deleteRecursively()
                    shareRoot.mkdirs()
                    files.prepare(ids, shareRoot).map { it.file }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.w(TAG, "Share export failed: ${failure.javaClass.simpleName}")
                emptyList()
            }
            share.value = if (made.isEmpty()) ShareState(failed = true) else ShareState(files = made)
        }
    }

    override fun onCleared() {
        controller.stop()
        super.onCleared()
    }

    private companion object {
        const val TAG = "Transfer"
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** The export cache, the one folder the app's FileProvider exposes (`file_paths.xml`, `cache-path export/`). */
        const val EXPORT_FOLDER = "export"
        const val SESSION_FOLDER = "transfer"
        const val SHARE_FOLDER = "transfer-share"
    }
}
