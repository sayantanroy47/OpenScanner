// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.extract.ExpiryReader
import app.openscanner.core.domain.extract.ExpirySuggester
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpiryState
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.Person
import app.openscanner.core.model.PersonDocument
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.TrashItemId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * One entity's page: its documents, their expiry, and the documents that could still be assigned to it.
 *
 * [now] is the instant expiry is judged against, read once when the state is built, so a page shows one consistent "expires in" line.
 * [deleted] becomes true after the entity is removed, so the screen can leave.
 */
data class PersonUiState(
    val loaded: Boolean = false,
    val person: Person? = null,
    val documents: List<PersonDocument> = emptyList(),
    val assignable: List<Document> = emptyList(),
    val pinned: Boolean = false,
    val now: Instant = Instant.fromEpochMilliseconds(0),
    val deleted: Boolean = false,
    /** The entity's row in Trash after a delete, which the snackbar's Undo puts back; null otherwise. */
    val trashed: TrashItemId? = null,
    val failed: Boolean = false,
    /**
     * The expiry the text of each assigned document without a date suggests (FR-LIB-015). A suggestion is offered, never applied: the
     * person accepts it with one tap, or does not.
     */
    val suggestions: Map<DocumentId, ExpirySuggester.Suggestion> = emptyMap(),
) {
    /** The soonest expiry state on the page, for the page's one reminder line. */
    val reminder: ExpiryState
        get() = documents
            .map { ExpiryState.of(it.expiresAt, now) }
            .minByOrNull { state -> REMINDER_ORDER.indexOf(state) }
            ?: ExpiryState.NONE

    private companion object {
        /** The states from the most urgent to none, so the page's reminder is the one the person must see first. */
        val REMINDER_ORDER = listOf(ExpiryState.EXPIRED, ExpiryState.SOON, ExpiryState.OK, ExpiryState.NONE)
    }
}

/** What the person can do on an entity's page. */
sealed interface PersonAction {
    /** Assigns the given live documents to this entity. */
    data class Assign(val documents: List<DocumentId>) : PersonAction

    /** Takes one document off this entity. */
    data class Unassign(val document: DocumentId) : PersonAction

    /** Sets the expiry of one assignment, or clears it with null. */
    data class SetExpiry(val document: DocumentId, val expiresAt: Instant?) : PersonAction

    /** Accepts the suggested expiry of one assignment: the person's tap, which is what sets it. */
    data class AcceptSuggestion(val document: DocumentId) : PersonAction

    data class Rename(val name: String) : PersonAction

    /** Moves the entity to Trash, with Undo. Its documents stay in the library. */
    data object Delete : PersonAction

    /** Puts this entity on Home, or takes it off. */
    data object TogglePinned : PersonAction

    data object DismissError : PersonAction
}

/**
 * One person, pet, vehicle or home (M2 6.6, FR-LIB-015, FR-UX-013).
 *
 * Reminders are only shown here, when the person opens the page. Nothing is scheduled and nothing notifies, so an expiry date never
 * wakes the phone or leaves the device.
 */
@AssistedInject
class PersonViewModel(
    @Assisted private val personId: PersonId,
    private val people: PersonRepository,
    private val documents: DocumentRepository,
    private val tiles: HomeTileRepository,
    private val expiry: ExpiryReader,
    /** The one Trash (Milestone R D3): a deleted entity waits there for 30 days. */
    private val trash: TrashRepository,
) : ViewModel() {
    /** The extras key the entity's id travels under. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(PersonViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PersonViewModel =
            create(extras.get(PERSON_ID) ?: error("PersonViewModel needs $PERSON_ID"))

        fun create(@Assisted personId: PersonId): PersonViewModel
    }

    private val failed = MutableStateFlow(false)

    /** The entity's row in Trash once deleted, for the Undo the screen offers as it closes. */
    private val trashed = MutableStateFlow<TrashItemId?>(null)
    private val suggestions = MutableStateFlow<Map<DocumentId, ExpirySuggester.Suggestion>>(emptyMap())

    /** The flags and suggestions the screen's own work sets, combined into one flow so the state keeps a small arity. */
    private val own = combine(failed, suggestions, trashed) { broken, offered, binned -> Triple(broken, offered, binned) }

    val state: StateFlow<PersonUiState> = combine(
        people.observeAll(),
        people.observeDocuments(personId),
        documents.observeLive(),
        tiles.observeTiles(),
        own,
    ) { all, assigned, live, pins, flags ->
        val person = all.firstOrNull { it.id == personId }
        val assignedIds = assigned.map { it.document.id }.toSet()
        PersonUiState(
            loaded = true,
            person = person,
            documents = assigned,
            assignable = live.filter { it.id !in assignedIds },
            pinned = pins.any { it.kind == HomeTileKind.PERSON && it.targetId == personId.value },
            now = Clock.System.now(),
            deleted = flags.third != null,
            trashed = flags.third,
            failed = flags.first,
            suggestions = flags.second,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = PersonUiState(),
    )

    init {
        // Each assigned document without an expiry is read again when the set of those documents changes, so a suggestion follows the
        // document. The query emits on every document write, so the OCR is read only when that set is different (library-organise #19).
        // A suggestion that cannot be read is simply not offered: nothing on the page waits for it, so it does not fail the screen.
        guardedLaunch {
            people.observeDocuments(personId)
                .map { assigned -> assigned.filter { it.expiresAt == null }.map { it.document.id } }
                .distinctUntilChanged()
                .collect { undated -> suggestions.value = offersFor(undated) }
        }
    }

    /** What each of the assigned documents without a date suggests, judged against today. */
    private suspend fun offersFor(undated: List<DocumentId>): Map<DocumentId, ExpirySuggester.Suggestion> {
        val today = LocalDate.now(ZoneId.systemDefault())
        val locale = Locale.getDefault()
        return undated
            .mapNotNull { id -> expiry.suggestFor(id, locale, today)?.let { id to it } }
            .toMap()
    }

    fun onAction(action: PersonAction) {
        guardedLaunch(onFailed = { failed.value = true }) {
            val result = when (action) {
                is PersonAction.Assign -> {
                    people.assign(action.documents, personId)
                }

                is PersonAction.Unassign -> {
                    people.unassign(action.document, personId)
                }

                is PersonAction.SetExpiry -> {
                    people.setExpiry(action.document, personId, action.expiresAt)
                }

                is PersonAction.AcceptSuggestion -> {
                    val offered = state.value.suggestions[action.document] ?: return@guardedLaunch
                    val day = offered.date.atStartOfDay(ZoneId.systemDefault()).toInstant()
                    people.setExpiry(action.document, personId, Instant.fromEpochMilliseconds(day.toEpochMilli()))
                }

                is PersonAction.Rename -> {
                    people.rename(personId, action.name)
                }

                // To Trash at once (Y1 + Y2), with Undo: the documents stay, and Put back assigns them again.
                PersonAction.Delete -> {
                    val item = people.deleteToTrash(personId, trash)
                    trashed.value = item?.id
                    if (item != null) OsResult.success(Unit) else OsResult.failure(OsError.NotFound)
                }

                PersonAction.TogglePinned -> {
                    if (state.value.pinned) {
                        tiles.unpin(HomeTileKind.PERSON, personId.value)
                    } else {
                        tiles.pin(HomeTileKind.PERSON, personId.value)
                    }
                }

                PersonAction.DismissError -> {
                    failed.value = false
                    return@guardedLaunch
                }
            }
            failed.value = !result.isSuccess
        }
    }

    /** The snackbar's Undo after a delete: a plain suspend call, so it still puts the thing back after the screen has closed. */
    suspend fun putBack(item: TrashItemId): Boolean = trash.putBack(item)

    companion object {
        /** The extras key the entity's id travels under. */
        val PERSON_ID: CreationExtras.Key<PersonId> = object : CreationExtras.Key<PersonId> {}

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
