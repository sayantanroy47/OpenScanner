// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.model.Person
import app.openscanner.core.model.PersonKind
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
import kotlinx.coroutines.flow.update

/** The people, pets, vehicles and homes the library knows, and whether the last add failed. */
data class PeopleUiState(
    val people: List<Person> = emptyList(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
    /** How many adds were saved; a screen clears its form when this moves (A9c-DEF03). */
    val added: Int = 0,
)

/** What the person can do on the people screen. */
sealed interface PeopleAction {
    /** Adds an entity of [kind]; a blank name is refused. */
    data class Add(val name: String, val kind: PersonKind) : PeopleAction

    data object DismissError : PeopleAction
}

/**
 * The people screen's state (M2 6.6, FR-LIB-015): the entities, and how to add one.
 *
 * Each entity is one tile with the count of documents assigned to it. Adding one needs only a name and a kind; the documents come later,
 * from the entity's own page.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PeopleViewModel(
    private val people: PersonRepository,
) : ViewModel() {
    private val failed = MutableStateFlow(false)
    private val added = MutableStateFlow(0)

    /** A save that worked counts in [added], so the screen clears its form; one that failed keeps the text and says so. */
    private fun recordAdd(saved: Boolean) {
        failed.value = !saved
        if (saved) added.update { it + 1 }
    }

    val state: StateFlow<PeopleUiState> = combine(people.observeAll(), failed, added) { list, broken, saved ->
        PeopleUiState(people = list, loaded = true, failed = broken, added = saved)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = PeopleUiState(),
    )

    fun onAction(action: PeopleAction) {
        when (action) {
            is PeopleAction.Add -> guardedLaunch(onFailed = { failed.value = true }) {
                recordAdd(people.create(action.name, action.kind).isSuccess)
            }

            PeopleAction.DismissError -> failed.value = false
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
