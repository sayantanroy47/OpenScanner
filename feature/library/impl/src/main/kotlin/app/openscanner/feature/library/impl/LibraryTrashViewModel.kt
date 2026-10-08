// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** What the trash screen shows. */
data class TrashUiState(
    val documents: List<Document> = emptyList(),
    /** The instant "days left" is measured from, so a test can pin it instead of reading the clock. */
    val now: Instant = Instant.fromEpochMilliseconds(0),
    val lastRestored: Document? = null,
    val lastPurged: Document? = null,
)

/** What a user can do on the trash screen. */
sealed interface TrashAction {
    data class Restore(val id: DocumentId) : TrashAction

    data class Purge(val id: DocumentId) : TrashAction

    /** Puts a document back in the trash after a restore the user regretted (FR-UX-005). */
    data class UndoRestore(val id: DocumentId) : TrashAction

    data object DismissUndo : TrashAction
}

/**
 * The trash's state (FR-LIB-006).
 *
 * **Restore is undoable and purge is not**, and that asymmetry is the whole design. A restore is undone by
 * trashing the document again: cheap, lossless, and the files never moved. A purge deletes the files, so
 * there is nothing left to undo — which is why [TrashUiState.lastPurged] produces a plain message and never
 * an undo affordance. An Undo button whose callback cannot do anything would be worse than none.
 *
 * **All time here is `kotlin.time`**, matching `Document.trashedAt` and the rest of the app. Mixing in
 * `java.time` is what made the first attempt at this class fail to compile: `java.time.Duration.between`
 * takes a `Temporal`, and a `kotlin.time.Instant` is not one, so the two do not meet without a conversion.
 * The arithmetic below therefore stays in `kotlin.time`, and only the final *display* string crosses over.
 *
 * Retention is measured from `trashedAt`, which the trash's own query already orders by, so a document's
 * remaining days need no second query.
 *
 * ## The clock is a field, not a constructor parameter (1.1-19 step 5)
 *
 * It was `private val clock: Clock = Clock.System`, and the graph cannot bind that: **Metro treats a
 * parameter with a default value as a required binding**, so `Clock` would need a `@Provides` and a
 * qualifier to say *which* clock. A private field says the same thing without putting a second `Clock`
 * binding in the graph for every other class to trip over. It is still one seam — a test that needs a
 * fixed clock can pass one to whatever constructs this ViewModel.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class LibraryTrashViewModel(
    private val repository: DocumentRepository,
    private val actions: DocumentActions,
) : ViewModel() {
    private val clock: Clock = Clock.System
    private val lastRestored = MutableStateFlow<Document?>(null)
    private val lastPurged = MutableStateFlow<Document?>(null)

    val state: StateFlow<TrashUiState> = combine(
        repository.observeTrash(),
        lastRestored,
        lastPurged,
    ) { documents, restored, purged ->
        TrashUiState(
            documents = documents.sortedByDescending { it.trashedAt },
            now = clock.now(),
            lastRestored = restored,
            lastPurged = purged,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TrashUiState(),
    )

    fun onAction(action: TrashAction) {
        viewModelScope.launch {
            when (action) {
                is TrashAction.Restore -> {
                    val document = state.value.documents.firstOrNull { it.id == action.id }
                    actions.restore(action.id)
                    lastRestored.value = document
                }

                is TrashAction.Purge -> {
                    val document = state.value.documents.firstOrNull { it.id == action.id }
                    actions.purge(action.id)
                    lastPurged.value = document
                }

                is TrashAction.UndoRestore -> {
                    actions.trash(action.id)
                    lastRestored.value = null
                }

                TrashAction.DismissUndo -> {
                    lastRestored.value = null
                    lastPurged.value = null
                }
            }
        }
    }

    companion object {
        /**
         * How long a deleted document stays restorable.
         *
         * The same 30 the purge worker uses, and stated here because **the screen promises this number to
         * the user**. A figure shown on screen and a figure in a worker that drifted apart would make the
         * promise false, and nothing would fail to compile.
         */
        const val RETENTION_DAYS: Int = 30

        /**
         * Days left before a document is purged, floored at zero.
         *
         * Floored rather than allowed to go negative: the purge worker runs on a schedule, so a document can
         * sit past its window for hours, and "−1 days left" is a worse thing to show a user than "0".
         *
         * A document with no `trashedAt` should not be in the trash at all, so it reports the full window
         * rather than zero — showing "0 days left" for a data inconsistency would invite the user to delete
         * something that had never been deleted.
         */
        fun daysLeft(document: Document, now: Instant): Int {
            val trashed = document.trashedAt ?: return RETENTION_DAYS
            val elapsed = now - trashed
            val remaining = RETENTION_DAYS.days - elapsed
            return remaining.inWholeDays.toInt().coerceAtLeast(0)
        }
    }
}
