// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.rules.DryRunReport
import app.openscanner.core.domain.rules.RuleEngine
import app.openscanner.core.domain.rules.UndoResult
import app.openscanner.core.model.Folder
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.Tag
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.RuleEditRoute
import app.openscanner.core.navigation.RuleLogRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The rules, in the order they run, for the section in Settings (FR-WFL-001). */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RulesListViewModel(
    private val store: RuleStore,
    private val navigator: AppNavigator,
) : ViewModel() {
    val rules: StateFlow<List<Rule>> = store.observeRules().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS),
        initialValue = emptyList(),
    )

    fun setEnabled(rule: Rule, enabled: Boolean) {
        viewModelScope.launch { store.save(rule.copy(enabled = enabled)) }
    }

    /** Moves [rule] one place earlier (`-1`) or later (`+1`) in the order the rules run. */
    fun move(rule: Rule, direction: Int) {
        viewModelScope.launch {
            val ids = rules.value.map { it.id }.toMutableList()
            val from = ids.indexOf(rule.id)
            val to = from + direction
            if (from < 0 || to !in ids.indices) return@launch
            ids.removeAt(from)
            ids.add(to, rule.id)
            store.reorder(ids)
        }
    }

    fun delete(rule: Rule) {
        viewModelScope.launch { store.delete(rule.id) }
    }

    fun openNew() {
        navigator.goTo(RuleEditRoute(null))
    }

    fun openRule(id: RuleId) {
        navigator.goTo(RuleEditRoute(id.value))
    }

    fun openLog() {
        navigator.goTo(RuleLogRoute)
    }

    private companion object {
        const val STOP_AFTER_MILLIS = 5_000L
    }
}

/** What the rule editor shows. [draft] is what the person has typed, saved or not. */
data class RuleEditorState(
    val loaded: Boolean = false,
    val draft: RuleDraft = RuleDraft.blank(),
    val tags: List<Tag> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val destinations: List<String> = emptyList(),
    /** The names of the destination profiles, by their `profile:<id>` id, for the "Send to" picker (M7 phase 7.1). */
    val profileNames: Map<String, String> = emptyMap(),
    /** Set after "Preview": what the rule would do to the most recent documents. Null until asked. */
    val preview: DryRunReport? = null,
    /** Whether the draft's problems are shown: they appear after the first attempt to save. */
    val showProblems: Boolean = false,
)

/** Everything the editor screen can ask for. The screen sends these; the view model applies them. */
sealed interface RuleEditorAction {
    data class Name(val text: String) : RuleEditorAction
    data class Trigger(val trigger: RuleTrigger) : RuleEditorAction
    data class AnyOf(val anyOf: Boolean) : RuleEditorAction
    data class Stop(val stop: Boolean) : RuleEditorAction
    data class Hold(val hold: Boolean) : RuleEditorAction
    data class AddCondition(val kind: ConditionKind) : RuleEditorAction
    data class ReplaceCondition(val index: Int, val condition: RuleCondition) : RuleEditorAction
    data class RemoveCondition(val index: Int) : RuleEditorAction
    data class AddAction(val kind: ActionKind) : RuleEditorAction
    data class ReplaceAction(val index: Int, val action: RuleAction) : RuleEditorAction
    data class RemoveAction(val index: Int) : RuleEditorAction
    data object Preview : RuleEditorAction
    data object Save : RuleEditorAction
    data object Delete : RuleEditorAction
}

/**
 * The rule editor (FR-WFL-001, FR-WFL-002): one draft, edited in place, with a preview over the most recent documents that writes
 * nothing, and a save that refuses a draft the engine could not run.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RuleEditorViewModel(
    private val store: RuleStore,
    private val engine: RuleEngine,
    private val documents: DocumentRepository,
    private val tagRepository: TagRepository,
    private val folderRepository: FolderRepository,
    private val navigator: AppNavigator,
    private val profiles: DestinationProfileRepository,
) : ViewModel() {
    private val state = MutableStateFlow(RuleEditorState())
    val uiState: StateFlow<RuleEditorState> = state

    private var started = false

    /** Opens the rule [ruleId], or a new rule for null. Calling it again does nothing, so a recomposition never resets the draft. */
    fun start(ruleId: String?) {
        if (started) return
        started = true
        viewModelScope.launch {
            val rule = ruleId?.let { store.rule(RuleId(it)) }
            val draft = rule?.let(RuleDraft::of) ?: RuleDraft.blank()
            state.value = state.value.copy(
                loaded = true,
                draft = draft,
                tags = tagRepository.observeAll().first(),
                folders = folderRepository.observeAll().first(),
                destinations = engine.offeredDestinations().sorted(),
                profileNames = profiles.all().associate { DestinationIds.profile(it.id) to it.name },
            )
        }
    }

    /** The one entry point the screen uses; each action is one of the methods below. */
    fun onAction(action: RuleEditorAction) {
        when (action) {
            is RuleEditorAction.Name -> setName(action.text)
            is RuleEditorAction.Trigger -> setTrigger(action.trigger)
            is RuleEditorAction.AnyOf -> setAnyOf(action.anyOf)
            is RuleEditorAction.Stop -> setStopProcessing(action.stop)
            is RuleEditorAction.Hold -> setHoldWhenUnsure(action.hold)
            is RuleEditorAction.AddCondition -> addCondition(action.kind)
            is RuleEditorAction.ReplaceCondition -> replaceCondition(action.index, action.condition)
            is RuleEditorAction.RemoveCondition -> removeCondition(action.index)
            is RuleEditorAction.AddAction -> addAction(action.kind)
            is RuleEditorAction.ReplaceAction -> replaceAction(action.index, action.action)
            is RuleEditorAction.RemoveAction -> removeAction(action.index)
            RuleEditorAction.Preview -> preview()
            RuleEditorAction.Save -> save()
            RuleEditorAction.Delete -> delete()
        }
    }

    private fun setName(name: String) = edit { copy(name = name) }

    fun setTrigger(trigger: RuleTrigger) = edit { copy(trigger = trigger) }

    fun setAnyOf(anyOf: Boolean) = edit { copy(anyOf = anyOf) }

    fun setStopProcessing(stop: Boolean) = edit { copy(stopProcessing = stop) }

    fun setHoldWhenUnsure(hold: Boolean) = edit { copy(holdWhenUnsure = hold) }

    fun addCondition(kind: ConditionKind) = edit { withCondition(kind) }

    fun replaceCondition(index: Int, condition: RuleCondition) = edit { replacingCondition(index, condition) }

    fun removeCondition(index: Int) = edit { removingCondition(index) }

    fun addAction(kind: ActionKind) = edit { withAction(kind) }

    fun replaceAction(index: Int, action: RuleAction) = edit { replacingAction(index, action) }

    fun removeAction(index: Int) = edit { removingAction(index) }

    /** Plans the draft over the most recent documents. Writes nothing. */
    fun preview() {
        viewModelScope.launch {
            val recent = documents.observeRecent(PREVIEW_DOCUMENTS).first().map { it.id }
            val report = engine.dryRun(state.value.draft.toRule(now()), recent)
            state.value = state.value.copy(preview = report)
        }
    }

    /** Saves the draft. A draft with a problem is not saved; the problems are shown instead. Returns true when saved. */
    fun save(onSaved: () -> Unit = { navigator.back() }) {
        val current = state.value
        if (!current.draft.canSave) {
            state.value = current.copy(showProblems = true)
            return
        }
        viewModelScope.launch {
            store.save(current.draft.toRule(now()))
            onSaved()
        }
    }

    /** Removes the rule the editor opened. A new rule has nothing to remove. */
    fun delete() {
        val id = state.value.draft.id ?: return
        viewModelScope.launch {
            store.delete(id)
            navigator.back()
        }
    }

    /** Applies [change] to the draft. A change clears the preview, which was made from the draft before it. */
    private fun edit(change: RuleDraft.() -> RuleDraft) {
        val current = state.value
        state.value = current.copy(draft = current.draft.change(), preview = null)
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val PREVIEW_DOCUMENTS = 25
    }
}

/** What the rule log shows, with the actions the person can take on each entry (FR-WFL-001: undo, held matches). */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RuleLogViewModel(
    private val store: RuleStore,
    private val engine: RuleEngine,
    private val profiles: DestinationProfileRepository,
) : ViewModel() {
    val entries: StateFlow<List<RuleLogEntry>> = store.observeEntries(LOG_LIMIT).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS),
        initialValue = emptyList(),
    )

    /** The names of the destination profiles, by their `profile:<id>` id, so a log line names the profile a send went through. */
    val profileNames: StateFlow<Map<String, String>> = profiles.observeAll().map { saved ->
        saved.associate { DestinationIds.profile(it.id) to it.name }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS),
        initialValue = emptyMap(),
    )

    /** Takes back an applied entry. The result is handed to [onResult] so the screen can say what happened. */
    fun undo(entry: RuleLogEntry, onResult: (UndoResult) -> Unit = {}) {
        viewModelScope.launch { onResult(engine.undo(entry.id)) }
    }

    /** Runs a held entry's actions now. */
    fun apply(entry: RuleLogEntry) {
        if (entry.status != RuleLogStatus.HELD) return
        viewModelScope.launch { engine.applyHeld(entry.id) }
    }

    /** Drops a held entry without running it. */
    fun dismiss(entry: RuleLogEntry) {
        if (entry.status != RuleLogStatus.HELD) return
        viewModelScope.launch { engine.dismissHeld(entry.id) }
    }

    private companion object {
        const val LOG_LIMIT = 200
        const val STOP_AFTER_MILLIS = 5_000L
    }
}

