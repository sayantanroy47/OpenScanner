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
import kotlinx.coroutines.launch

/** The people, pets, vehicles and homes the library knows, and whether the last add failed. */
data class PeopleUiState(
    val people: List<Person> = emptyList(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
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

    val state: StateFlow<PeopleUiState> = combine(people.observeAll(), failed) { list, broken ->
        PeopleUiState(people = list, loaded = true, failed = broken)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = PeopleUiState(),
    )

    fun onAction(action: PeopleAction) {
        when (action) {
            is PeopleAction.Add -> viewModelScope.launch {
                failed.value = !people.create(action.name, action.kind).isSuccess
            }

            PeopleAction.DismissError -> failed.value = false
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
