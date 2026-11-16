// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.domain.correspondent.Correspondent
import app.openscanner.core.domain.correspondent.CorrespondentDocument
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.suggest.AiChange
import app.openscanner.core.domain.suggest.Choice
import app.openscanner.core.domain.suggest.RuleMatchSuggestions
import app.openscanner.core.domain.suggest.Suggestion
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionPicker
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** The four parts of the inbox. */
enum class InboxTab { REVIEW, HISTORY, PEOPLE, FIELDS }

/** What the last action did, shown once as a notice. */
enum class InboxNotice { ACCEPTED, REJECTED, UNDONE, REFUSED }

/**
 * An accept or a reject that the person can take back from an Undo snackbar (A9e-019). [changeId] is the AI change the accept made,
 * when it changed the document; an undo takes that change back and then puts the suggestion in the inbox again.
 */
data class Taken(val suggestionId: String, val changeId: String?, val rejected: Boolean)

/**
 * What the inbox shows (M6 6.1-01, 6.1-02, 6.1-04, 6.1-05). [editing] is the suggestion whose value the person is changing, if any.
 * [openCorrespondent] is the correspondent whose documents are listed under it. [taken] is the accept or reject the Undo snackbar offers.
 */
data class InboxState(
    val tab: InboxTab = InboxTab.REVIEW,
    val pending: List<Suggestion> = emptyList(),
    val history: List<AiChange> = emptyList(),
    /** The names of the folders, tags and correspondents, by id, so a history row names them rather than showing an id (A9e-021). */
    val names: Map<String, String> = emptyMap(),
    val correspondents: List<Correspondent> = emptyList(),
    val openCorrespondent: String? = null,
    val openDocuments: List<CorrespondentDocument> = emptyList(),
    val docType: DocumentType = DocumentType.RECEIPT,
    val fieldDefs: List<CustomFieldDef> = emptyList(),
    val editing: Suggestion? = null,
    val notice: InboxNotice? = null,
    val taken: Taken? = null,
    /** The top learned alternatives for each folder, tag or type suggestion, keyed by the suggestion's id. */
    val alternatives: Map<String, List<Choice>> = emptyMap(),
    /** The suggestion whose full list ("choose another") is open, and the list. */
    val pickerFor: String? = null,
    val pickerOptions: List<Choice> = emptyList(),
)

/** What the person did on the inbox. */
sealed interface InboxAction {
    data class SelectTab(val tab: InboxTab) : InboxAction
    data class Accept(val suggestionId: String) : InboxAction
    data class AcceptEdited(val suggestionId: String, val value: String) : InboxAction
    /** Files a folder, tag or type suggestion under [choice] instead of the one proposed. */
    data class AcceptChoice(val suggestionId: String, val choice: Choice) : InboxAction
    /** Opens "choose another" for a folder, tag or type suggestion of [kind]. */
    data class OpenPicker(val suggestionId: String, val kind: String) : InboxAction
    data object ClosePicker : InboxAction
    data class Reject(val suggestionId: String) : InboxAction
    /** Takes back the accept or reject [offer], from its Undo snackbar (A9e-019). */
    data class UndoTaken(val offer: Taken) : InboxAction
    /** The Undo snackbar for [offer] closed without an Undo: it is no longer offered (A9e-019). */
    data class TakenClosed(val offer: Taken) : InboxAction
    /** Opens the editor for [suggestionId], or closes it for null. */
    data class StartEdit(val suggestionId: String?) : InboxAction
    data class Undo(val changeId: String) : InboxAction
    data class OpenCorrespondent(val correspondentId: String) : InboxAction
    data class SelectDocType(val docType: DocumentType) : InboxAction
    data class AddField(val name: String, val kind: FieldKind, val choices: List<String>) : InboxAction
    data class RemoveField(val fieldId: String) : InboxAction
    data object DismissNotice : InboxAction
}

/**
 * The inbox's rules, apart from the screen and the store (M6 6.1).
 *
 * A suggestion's value can be edited when it is a value a person can type: a name, a title, a date, a correspondent, a custom field. A
 * folder, a tag or a type is chosen from a list, so it is accepted or rejected as offered. A new custom field needs a name nobody else
 * on its type uses, and two options at least when it is a choice.
 */
object InboxRules {
    fun editable(kind: String): Boolean = when {
        SuggestionKinds.fieldIdOf(kind) != null -> {
            true
        }

        else -> {
            kind == SuggestionKinds.NAME || kind == SuggestionKinds.TITLE ||
                kind == SuggestionKinds.DATE || kind == SuggestionKinds.CORRESPONDENT
        }
    }

    fun newFieldIsValid(name: String, kind: FieldKind, choices: List<String>, takenNames: Collection<String>): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > CustomFieldRepository.MAX_NAME) return false
        if (takenNames.any { it.equals(clean, ignoreCase = true) }) return false
        if (kind == FieldKind.CHOICE && choices.map { it.trim() }.filter { it.isNotEmpty() }.distinct().size < 2) return false
        return true
    }
}

/**
 * The inbox's ViewModel (M6 6.1). It combines the repositories' flows into one [InboxState] and turns each [InboxAction] into the
 * use case that does it; every use case records its change, so nothing the inbox does is unrecorded or un-undoable.
 */
class InboxViewModel(
    private val suggestions: SuggestionRepository,
    private val actions: SuggestionActions,
    private val correspondents: CorrespondentRepository,
    private val fields: CustomFieldRepository,
    /** The rules engine's held matches, as suggestions, that wait beside the stored ones (M6 6.5 integration). */
    private val heldMatches: Flow<List<Suggestion>> = flowOf(emptyList()),
    /** The names of the folders and tags, by id, for the history rows (A9e-021). Nothing named when not given. */
    private val folderAndTagNames: Flow<Map<String, String>> = flowOf(emptyMap()),
) : ViewModel() {
    private val tab = MutableStateFlow(InboxTab.REVIEW)
    private val notice = MutableStateFlow<InboxNotice?>(null)
    private val editing = MutableStateFlow<String?>(null)
    private val openCorrespondent = MutableStateFlow<String?>(null)
    private val docType = MutableStateFlow(DocumentType.RECEIPT)
    private val taken = MutableStateFlow<Taken?>(null)

    private val openDocuments: Flow<List<CorrespondentDocument>> = openCorrespondent.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else correspondents.observeDocuments(id)
    }
    private val fieldDefs: Flow<List<CustomFieldDef>> = docType.flatMapLatest { type -> fields.observeDefs(type.id) }

    /** The stored pending suggestions, then the rules' held matches. */
    private val pendingAll: Flow<List<Suggestion>> = combine(suggestions.observePending(), heldMatches) { stored, held ->
        stored + held
    }

    private val lists = combine(
        pendingAll,
        suggestions.observeHistory(),
        correspondents.observeAll(),
        fieldDefs,
        openDocuments,
    ) { pending, history, people, defs, documents ->
        Lists(pending, history, people, defs, documents)
    }

    /** The names a history row shows for a folder, a tag or a correspondent: the stored id is the key (A9e-021). */
    private val names: Flow<Map<String, String>> = combine(folderAndTagNames, correspondents.observeAll()) { named, people ->
        named + people.associate { it.id to it.name }
    }

    private val ui = combine(tab, notice, editing, openCorrespondent, docType) { t, n, e, o, d ->
        Ui(t, n, e, o, d)
    }

    /**
     * The learned alternatives of each pickable pending suggestion. Each one is read once, when its suggestion first appears, and kept
     * for as long as the suggestion is pending: a change to the list reads only the suggestions that are new, not every row again
     * (A9c-DEF02). A suggestion that leaves the list drops out of the cache.
     */
    private val alternativeCache = ConcurrentHashMap<String, List<Choice>>()

    private val alternatives: Flow<Map<String, List<Choice>>> = suggestions.observePending().mapLatest { pending ->
        val pickable = pending.filter { it.kind in SuggestionPicker.KINDS }
        alternativeCache.keys.retainAll(pickable.mapTo(HashSet()) { it.id })
        pickable.associate { suggestion ->
            suggestion.id to
                (alternativeCache[suggestion.id] ?: actions.alternatives(suggestion.id).also { alternativeCache[suggestion.id] = it })
        }
    }

    private val picker = MutableStateFlow<String?>(null)
    private val pickerOptions = MutableStateFlow<List<Choice>>(emptyList())

    private val pickerState = combine(alternatives, picker, pickerOptions) { alt, open, options ->
        Picker(alt, open, options)
    }

    val state: StateFlow<InboxState> = combine(lists, ui, pickerState, names, taken) { list, u, p, n, offer ->
        InboxState(
            tab = u.tab,
            pending = list.pending,
            history = list.history,
            names = n,
            correspondents = list.people,
            openCorrespondent = u.openCorrespondent,
            openDocuments = list.documents,
            docType = u.docType,
            fieldDefs = list.defs,
            editing = u.editing?.let { id -> list.pending.firstOrNull { it.id == id } },
            notice = u.notice,
            taken = offer,
            alternatives = p.alternatives,
            pickerFor = p.open,
            pickerOptions = p.options,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), InboxState())

    fun onAction(action: InboxAction) {
        when (action) {
            is InboxAction.SelectTab -> {
                tab.value = action.tab
            }

            is InboxAction.StartEdit -> {
                editing.value = action.suggestionId
            }

            is InboxAction.OpenPicker -> {
                viewModelScope.launch {
                    // A read or a write that throws says so on the notice, and does not end the app (A9b-002, A9c-X03).
                    writeOrRefuse {
                        picker.value = action.suggestionId
                        pickerOptions.value = actions.choices(action.kind)
                    }
                }
            }

            is InboxAction.ClosePicker -> {
                closePicker()
            }

            is InboxAction.AcceptChoice -> {
                viewModelScope.launch {
                    writeOrRefuse {
                        // Accepting an alternative files the document under it, and that is what teaches the learner.
                        val result = actions.accept(
                            action.suggestionId,
                            editedValue = action.choice.label,
                            editedTarget = action.choice.targetId,
                        )
                        notice.value = if (result.isSuccess) InboxNotice.ACCEPTED else InboxNotice.REFUSED
                        if (result.isSuccess) offerUndo(action.suggestionId, result.getOrNull(), rejected = false)
                        closePicker()
                    }
                }
            }

            is InboxAction.OpenCorrespondent -> {
                openCorrespondent.value =
                    if (openCorrespondent.value == action.correspondentId) null else action.correspondentId
            }

            is InboxAction.SelectDocType -> {
                docType.value = action.docType
            }

            is InboxAction.DismissNotice -> {
                notice.value = null
            }

            // Every write below goes through writeOrRefuse: a repository that throws (a full disk, a closed database) shows a
            // refusal and leaves the list as it was, instead of ending the app (A9b-002; the same rule as the field writes).
            is InboxAction.Accept -> {
                viewModelScope.launch {
                    writeOrRefuse {
                        val result = actions.accept(action.suggestionId)
                        notice.value = if (result.isSuccess) InboxNotice.ACCEPTED else InboxNotice.REFUSED
                        if (result.isSuccess) offerUndo(action.suggestionId, result.getOrNull(), rejected = false)
                        editing.value = null
                    }
                }
            }

            is InboxAction.AcceptEdited -> {
                viewModelScope.launch {
                    writeOrRefuse {
                        val result = actions.accept(action.suggestionId, editedValue = action.value)
                        notice.value = if (result.isSuccess) InboxNotice.ACCEPTED else InboxNotice.REFUSED
                        if (result.isSuccess) offerUndo(action.suggestionId, result.getOrNull(), rejected = false)
                        editing.value = null
                    }
                }
            }

            is InboxAction.Reject -> {
                viewModelScope.launch {
                    writeOrRefuse {
                        val rejected = actions.reject(action.suggestionId).isSuccess
                        notice.value = if (rejected) InboxNotice.REJECTED else InboxNotice.REFUSED
                        if (rejected) offerUndo(action.suggestionId, changeId = null, rejected = true)
                    }
                }
            }

            is InboxAction.UndoTaken -> {
                viewModelScope.launch {
                    writeOrRefuse { undoTaken(action.offer) }
                }
            }

            // Synchronous on purpose: the snackbar calls this as it closes, and the state must already be settled when it does.
            is InboxAction.TakenClosed -> {
                if (taken.value == action.offer) {
                    taken.value = null
                    if (notice.value == InboxNotice.ACCEPTED || notice.value == InboxNotice.REJECTED) notice.value = null
                }
            }

            is InboxAction.Undo -> {
                viewModelScope.launch {
                    writeOrRefuse {
                        notice.value = if (actions.undo(action.changeId).isSuccess) InboxNotice.UNDONE else InboxNotice.REFUSED
                    }
                }
            }

            is InboxAction.AddField -> {
                viewModelScope.launch {
                    // A failed write says so here; it must not end the app (A9c-X03).
                    writeOrRefuse {
                        val takenNames = fields.defsFor(docType.value.id).map { it.name }
                        notice.value = if (InboxRules.newFieldIsValid(action.name, action.kind, action.choices, takenNames) &&
                            fields.addDef(docType.value.id, action.name, action.kind, action.choices) != null
                        ) {
                            null
                        } else {
                            InboxNotice.REFUSED
                        }
                    }
                }
            }

            is InboxAction.RemoveField -> {
                viewModelScope.launch {
                    writeOrRefuse { fields.removeDef(action.fieldId) }
                }
            }
        }
    }

    /**
     * Offers the Undo snackbar for an accept or a reject of the stored suggestion [suggestionId] (A9e-019). A rule match is not offered:
     * its actions were run by the rules engine, and its undo is in the rule log, so it keeps its inline notice.
     */
    private fun offerUndo(suggestionId: String, changeId: String?, rejected: Boolean) {
        if (RuleMatchSuggestions.entryIdOf(suggestionId) != null) return
        taken.value = Taken(suggestionId, changeId, rejected)
    }

    /**
     * Takes back an accept or a reject: an accept's change is undone first, then the suggestion is put back in the inbox under its own
     * id. When the change cannot be undone the suggestion stays accepted, and the person is told so.
     */
    private suspend fun undoTaken(offer: Taken) {
        if (taken.value == offer) taken.value = null
        val undone = offer.changeId?.let { actions.undo(it).isSuccess } ?: true
        if (!undone) {
            notice.value = InboxNotice.REFUSED
            return
        }
        suggestions.reopen(offer.suggestionId)
        notice.value = InboxNotice.UNDONE
    }

    /**
     * Runs a write that the repository may throw from, and turns a failure into a refusal the screen shows. A cancellation is not a
     * failure and is rethrown, so a superseded write stops at once (A9c-X03).
     */
    private suspend fun writeOrRefuse(write: suspend () -> Unit) {
        try {
            write()
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            notice.value = InboxNotice.REFUSED
        }
    }

    /**
     * Closes "choose another". The options go with it: a closed picker must not keep its list on the state, or the next
     * suggestion's picker would open with the last one's choices.
     */
    private fun closePicker() {
        picker.value = null
        pickerOptions.value = emptyList()
    }

    private data class Lists(
        val pending: List<Suggestion>,
        val history: List<AiChange>,
        val people: List<Correspondent>,
        val defs: List<CustomFieldDef>,
        val documents: List<CorrespondentDocument>,
    )

    private data class Picker(
        val alternatives: Map<String, List<Choice>>,
        val open: String?,
        val options: List<Choice>,
    )

    private data class Ui(
        val tab: InboxTab,
        val notice: InboxNotice?,
        val editing: String?,
        val openCorrespondent: String?,
        val docType: DocumentType,
    )

    private companion object {
        const val STOP_AFTER_MS = 5_000L
    }
}
