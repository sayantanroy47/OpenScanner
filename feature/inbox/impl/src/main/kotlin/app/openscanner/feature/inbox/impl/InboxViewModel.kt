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

/** The four parts of the inbox. */
enum class InboxTab { REVIEW, HISTORY, PEOPLE, FIELDS }

/** What the last action did, shown once as a notice. */
enum class InboxNotice { ACCEPTED, REJECTED, UNDONE, REFUSED }

/**
 * What the inbox shows (M6 6.1-01, 6.1-02, 6.1-04, 6.1-05). [editing] is the suggestion whose value the person is changing, if any.
 * [openCorrespondent] is the correspondent whose documents are listed under it.
 */
data class InboxState(
    val tab: InboxTab = InboxTab.REVIEW,
    val pending: List<Suggestion> = emptyList(),
    val history: List<AiChange> = emptyList(),
    val correspondents: List<Correspondent> = emptyList(),
    val openCorrespondent: String? = null,
    val openDocuments: List<CorrespondentDocument> = emptyList(),
    val docType: DocumentType = DocumentType.RECEIPT,
    val fieldDefs: List<CustomFieldDef> = emptyList(),
    val editing: Suggestion? = null,
    val notice: InboxNotice? = null,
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
        SuggestionKinds.fieldIdOf(kind) != null -> true
        else -> kind == SuggestionKinds.NAME || kind == SuggestionKinds.TITLE ||
            kind == SuggestionKinds.DATE || kind == SuggestionKinds.CORRESPONDENT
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
) : ViewModel() {
    private val tab = MutableStateFlow(InboxTab.REVIEW)
    private val notice = MutableStateFlow<InboxNotice?>(null)
    private val editing = MutableStateFlow<String?>(null)
    private val openCorrespondent = MutableStateFlow<String?>(null)
    private val docType = MutableStateFlow(DocumentType.RECEIPT)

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

    private val ui = combine(tab, notice, editing, openCorrespondent, docType) { t, n, e, o, d ->
        Ui(t, n, e, o, d)
    }

    /** The learned alternatives of every pickable pending suggestion, recomputed when the pending list changes. */
    private val alternatives: Flow<Map<String, List<Choice>>> = suggestions.observePending().mapLatest { pending ->
        pending.filter { it.kind in SuggestionPicker.KINDS }.associate { it.id to actions.alternatives(it.id) }
    }

    private val picker = MutableStateFlow<String?>(null)
    private val pickerOptions = MutableStateFlow<List<Choice>>(emptyList())

    private val pickerState = combine(alternatives, picker, pickerOptions) { alt, open, options ->
        Picker(alt, open, options)
    }

    val state: StateFlow<InboxState> = combine(lists, ui, pickerState) { list, u, p ->
        InboxState(
            tab = u.tab,
            pending = list.pending,
            history = list.history,
            correspondents = list.people,
            openCorrespondent = u.openCorrespondent,
            openDocuments = list.documents,
            docType = u.docType,
            fieldDefs = list.defs,
            editing = u.editing?.let { id -> list.pending.firstOrNull { it.id == id } },
            notice = u.notice,
            alternatives = p.alternatives,
            pickerFor = p.open,
            pickerOptions = p.options,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), InboxState())

    fun onAction(action: InboxAction) {
        when (action) {
            is InboxAction.SelectTab -> tab.value = action.tab
            is InboxAction.StartEdit -> editing.value = action.suggestionId
            is InboxAction.OpenPicker -> viewModelScope.launch {
                picker.value = action.suggestionId
                pickerOptions.value = actions.choices(action.kind)
            }
            is InboxAction.ClosePicker -> closePicker()
            is InboxAction.AcceptChoice -> viewModelScope.launch {
                // Accepting an alternative files the document under it, and that is what teaches the learner.
                notice.value = if (actions.accept(
                        action.suggestionId,
                        editedValue = action.choice.label,
                        editedTarget = action.choice.targetId,
                    ).isSuccess
                ) {
                    InboxNotice.ACCEPTED
                } else {
                    InboxNotice.REFUSED
                }
                closePicker()
            }
            is InboxAction.OpenCorrespondent -> openCorrespondent.value =
                if (openCorrespondent.value == action.correspondentId) null else action.correspondentId
            is InboxAction.SelectDocType -> docType.value = action.docType
            is InboxAction.DismissNotice -> notice.value = null
            is InboxAction.Accept -> viewModelScope.launch {
                notice.value = if (actions.accept(action.suggestionId).isSuccess) InboxNotice.ACCEPTED else InboxNotice.REFUSED
                editing.value = null
            }
            is InboxAction.AcceptEdited -> viewModelScope.launch {
                notice.value = if (actions.accept(action.suggestionId, editedValue = action.value).isSuccess) {
                    InboxNotice.ACCEPTED
                } else {
                    InboxNotice.REFUSED
                }
                editing.value = null
            }
            is InboxAction.Reject -> viewModelScope.launch {
                notice.value = if (actions.reject(action.suggestionId).isSuccess) InboxNotice.REJECTED else InboxNotice.REFUSED
            }
            is InboxAction.Undo -> viewModelScope.launch {
                notice.value = if (actions.undo(action.changeId).isSuccess) InboxNotice.UNDONE else InboxNotice.REFUSED
            }
            is InboxAction.AddField -> viewModelScope.launch {
                val takenNames = fields.defsFor(docType.value.id).map { it.name }
                notice.value = if (InboxRules.newFieldIsValid(action.name, action.kind, action.choices, takenNames) &&
                    fields.addDef(docType.value.id, action.name, action.kind, action.choices) != null
                ) {
                    null
                } else {
                    InboxNotice.REFUSED
                }
            }
            is InboxAction.RemoveField -> viewModelScope.launch { fields.removeDef(action.fieldId) }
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
