// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.trash.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.trash.TrashEntry
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.TrashFilter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Instant

/** The one question Trash can be asking: Delete forever for one row, or Empty Trash for all of them (D5). */
sealed interface TrashConfirm {
    data class DeleteForever(val entry: TrashEntry) : TrashConfirm

    data object Empty : TrashConfirm
}

/** What the last action did, said once in the app's snackbar. [token] tells two notices of the same kind apart. */
data class TrashNotice(
    val kind: Kind,
    val title: String,
    val count: Int,
    val token: Long,
    /** The document a Put back restored, which the snackbar's Undo sends to Trash again; null for anything else. */
    val undoDocument: DocumentId? = null,
) {
    enum class Kind { PUT_BACK, PUT_BACK_FAILED, DELETED_FOREVER, EMPTIED }
}

/** What the Trash screen shows. [loading] holds until the first read, so the empty state never flashes before the list. */
data class TrashUiState(
    val loading: Boolean = true,
    val entries: List<TrashEntry> = emptyList(),
    val filter: TrashFilter = TrashFilter.ALL,
    /** The instant "days left" is measured from, so a test can pin it instead of reading the clock. */
    val now: Instant = Instant.fromEpochMilliseconds(0),
    val confirm: TrashConfirm? = null,
    val notice: TrashNotice? = null,
) {
    /** The rows the chosen filter shows. */
    val shown: List<TrashEntry> get() = TrashRepository.filter(entries, filter)

    /** Each filter's count, for the chips. */
    val counts: Map<TrashFilter, Int> get() = TrashRepository.counts(entries)

    /** What Trash holds on the phone, for "Empty Trash?". */
    val totalBytes: Long get() = entries.sumOf { it.sizeBytes }

    fun daysLeft(entry: TrashEntry): Int = TrashRepository.daysLeft(entry.trashedAt, now)
}

/** What a person can do on the Trash screen. */
sealed interface TrashAction {
    data class SetFilter(val filter: TrashFilter) : TrashAction

    data class PutBack(val key: String) : TrashAction

    /** The snackbar's Undo after a document was put back: it goes to Trash again, lossless, as its files never moved. */
    data class UndoPutBack(val id: DocumentId) : TrashAction

    data class AskDeleteForever(val key: String) : TrashAction

    data object AskEmpty : TrashAction

    /** The sheet's danger button. */
    data object Confirm : TrashAction

    /** The sheet's safe button, Back, a drag or a scrim tap. */
    data object Dismiss : TrashAction

    data object NoticeShown : TrashAction
}

/**
 * The one Trash's state (Milestone R D3, the redesign's Y2): documents and every other removable thing, in one list.
 *
 * **Put back acts at once, and only the two deletes that cannot come back ask first** (D5): Delete forever on a row, and
 * Empty Trash. Both go through [TrashAction.Confirm], so the sheet is the only way to them. A document put back offers Undo
 * (it goes to Trash again, its files never moved); other kinds are only said, because putting a page or a rule back is
 * itself the undo of a delete.
 *
 * The clock is a field, not a constructor parameter: Metro would treat a parameter with a default as a required binding.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class TrashViewModel(
    private val trash: TrashRepository,
) : ViewModel() {
    private val clock: Clock = Clock.System
    private val filter = MutableStateFlow(TrashFilter.ALL)
    private val transient = MutableStateFlow(Transient())
    private var noticeToken = 0L

    val state: StateFlow<TrashUiState> = combine(trash.observeEntries(), filter, transient) { entries, chosen, held ->
        TrashUiState(
            loading = false,
            entries = entries,
            filter = chosen,
            now = clock.now(),
            confirm = held.confirm,
            notice = held.notice,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TrashUiState(),
    )

    fun onAction(action: TrashAction) {
        when (action) {
            is TrashAction.SetFilter -> filter.value = action.filter
            is TrashAction.PutBack -> entry(action.key)?.let(::putBack)
            is TrashAction.UndoPutBack -> viewModelScope.launch { trash.trashDocument(action.id) }
            is TrashAction.AskDeleteForever -> entry(action.key)?.let { found ->
                transient.update { it.copy(confirm = TrashConfirm.DeleteForever(found)) }
            }
            TrashAction.AskEmpty -> if (state.value.entries.isNotEmpty()) {
                transient.update { it.copy(confirm = TrashConfirm.Empty) }
            }
            TrashAction.Confirm -> confirm()
            TrashAction.Dismiss -> transient.update { it.copy(confirm = null) }
            TrashAction.NoticeShown -> transient.update { it.copy(notice = null) }
        }
    }

    private fun entry(key: String): TrashEntry? = state.value.entries.firstOrNull { it.key == key }

    private fun putBack(entry: TrashEntry) {
        viewModelScope.launch {
            val back = trash.putBack(entry)
            val document = (entry as? TrashEntry.DocumentEntry)?.document?.id
            notify(
                kind = if (back) TrashNotice.Kind.PUT_BACK else TrashNotice.Kind.PUT_BACK_FAILED,
                title = entry.title,
                undoDocument = document.takeIf { back },
            )
        }
    }

    private fun confirm() {
        val asked = transient.value.confirm ?: return
        // The sheet goes in the same change that starts the delete, so a second tap cannot ask twice.
        transient.update { it.copy(confirm = null) }
        // Not cancelled by the screen going away: a delete forever the person confirmed always finishes.
        viewModelScope.launch(NonCancellable) {
            when (asked) {
                is TrashConfirm.DeleteForever -> {
                    if (trash.deleteForever(asked.entry)) notify(TrashNotice.Kind.DELETED_FOREVER, asked.entry.title)
                }
                TrashConfirm.Empty -> {
                    val count = trash.emptyTrash()
                    notify(TrashNotice.Kind.EMPTIED, title = "", count = count)
                }
            }
        }
    }

    private fun notify(kind: TrashNotice.Kind, title: String, count: Int = 1, undoDocument: DocumentId? = null) {
        noticeToken++
        transient.update { it.copy(notice = TrashNotice(kind, title, count, noticeToken, undoDocument)) }
    }

    private data class Transient(val confirm: TrashConfirm? = null, val notice: TrashNotice? = null)
}
