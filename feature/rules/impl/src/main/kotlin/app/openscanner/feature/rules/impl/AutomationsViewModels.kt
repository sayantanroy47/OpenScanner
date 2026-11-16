// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.FailureNotices
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.rules.deleteAutomation
import app.openscanner.core.data.rules.indexOf
import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.recipe.AutomationFileCodec
import app.openscanner.core.domain.recipe.AutomationImport
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeStepRegistry
import app.openscanner.core.domain.rules.AutomationLog
import app.openscanner.core.domain.rules.AutomationLogLine
import app.openscanner.core.domain.rules.AutomationStats
import app.openscanner.core.domain.rules.DryRunReport
import app.openscanner.core.domain.rules.OtherAppsTrigger
import app.openscanner.core.domain.rules.RuleEngine
import app.openscanner.core.domain.rules.UndoResult
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrashKinds
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.Folder
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AutomationEditRoute
import app.openscanner.core.navigation.AutomationLogRoute
import app.openscanner.core.navigation.AutomationOtherAppsRoute
import app.openscanner.core.navigation.RecipeRunRoute
import app.openscanner.core.navigation.RecipeRunSetupRoute
import app.openscanner.core.navigation.TrashRoute
import app.openscanner.feature.sendto.api.DestinationIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One automation as the list shows it: the automation and how often it has run. */
data class AutomationRow(val automation: Automation, val stats: AutomationStats)

/** The names a sentence mentions, read from the library and the ledger. */
data class SentenceNames(
    val folders: List<Folder> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val categories: List<ExpenseCategory> = emptyList(),
    val profileNames: Map<String, String> = emptyMap(),
)

/** An automation just deleted to Trash, for the snackbar's Undo. */
data class TrashedAutomation(val itemId: TrashItemId, val name: String)

/** The longest name the delete snackbar shows before it is cut at a word (R.7 fix): the Undo line must stay on one line. */
internal const val SNACKBAR_NAME_LENGTH = 28

/**
 * The name the delete snackbar shows (R.7 fix). An automation with no name typed is named by its sentence, which can run long, so
 * the snackbar takes its first words and ends them with an ellipsis; a short name is shown whole.
 */
internal fun snackbarName(name: String, maxLength: Int = SNACKBAR_NAME_LENGTH): String {
    val plain = name.trim().replace(Regex("\\s+"), " ")
    if (plain.length <= maxLength) return plain
    val cut = plain.take(maxLength)
    val lastSpace = cut.lastIndexOf(' ')
    val words = if (lastSpace >= maxLength / 2) cut.substring(0, lastSpace) else cut
    return words.trimEnd(',', '.', ';', ':', '-') + ELLIPSIS
}

private const val ELLIPSIS = "…"

/** A file waiting to be written to the place the person picked. [token] changes on every export. */
data class PendingFile(val token: Long, val fileName: String, val text: String)

/** A short result the list words in a snackbar. The `_FAILED` ones are a call that threw, not a file the app refused. */
enum class AutomationsMessage {
    IMPORTED,
    IMPORT_REJECTED,
    IMPORT_UNREADABLE,
    IMPORT_FAILED,
    EXPORTED,
    EXPORT_FAILED,
    CHANGE_FAILED,
    DELETE_FAILED,
    LOAD_FAILED,
}

/** What the Automations list shows. Loading never shows the empty state. */
data class AutomationsUiState(
    val loading: Boolean = true,
    val rows: List<AutomationRow> = emptyList(),
    val otherAppsOn: Boolean = false,
    val names: SentenceNames = SentenceNames(),
    val inTrash: Int = 0,
    val message: AutomationsMessage? = null,
    val messageToken: Long = 0,
    val importProblems: List<RecipeProblem> = emptyList(),
    val pendingExport: PendingFile? = null,
    /** The token of the export whose save picker has been opened, so a recomposition does not open it again. */
    val launchedExportToken: Long? = null,
)

/**
 * The Automations list (Milestone R, R.7, A2): every automation as a sentence, in the order they run, with on/off, Run on…, delete
 * to Trash with Undo, the log, the "another app asks" entry, and the automation file's import and export.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AutomationsViewModel(
    private val store: RuleStore,
    private val navigator: AppNavigator,
    private val trash: TrashRepository,
    private val history: RecipeRunHistory,
    private val otherApps: OtherAppsTrigger,
    private val library: RecipeLibrary,
    tagRepository: TagRepository,
    folderRepository: FolderRepository,
    expenses: ExpenseRepository,
    profiles: DestinationProfileRepository,
) : ViewModel() {
    private val local = MutableStateFlow(AutomationsUiState())

    /** The names a sentence mentions: folders, tags, Expenses categories and destination profiles. */
    private val names = combine(
        folderRepository.observeAll(),
        tagRepository.observeAll(),
        expenses.observeCategories(),
        profiles.observeAll(),
    ) { folders, tags, categories, saved ->
        SentenceNames(folders, tags, categories, saved.associate { DestinationIds.profile(it.id) to it.name })
    }

    val state: StateFlow<AutomationsUiState> = combine(
        store.observeAutomations(),
        store.observeEntries(STATS_LOOKBACK),
        history.observeRuns(),
        otherApps.enabled,
        trash.observeCount(AutomationTrashKinds.AUTOMATION),
    ) { automations, entries, runs, appsOn, inTrash ->
        val stats = AutomationLog.statsOf(automations, entries, runs)
        Loaded(
            rows = automations.map { AutomationRow(it, stats[it.id] ?: AutomationStats(0, null)) },
            otherAppsOn = appsOn,
            inTrash = inTrash,
        )
    }.combine(names) { loaded, sentenceNames -> loaded to sentenceNames }.combine(local) { (loaded, sentenceNames), mine ->
        mine.copy(
            loading = false,
            rows = loaded.rows,
            otherAppsOn = loaded.otherAppsOn,
            names = sentenceNames,
            inTrash = loaded.inTrash,
        )
    }.catch { failure ->
        // A failed read is reported and said, rather than the skeleton staying up for ever, or the failure ending the app (A11c-036).
        FailureNotices.report("rules.list", failure)
        emit(AutomationsUiState(loading = false, message = AutomationsMessage.LOAD_FAILED, messageToken = 1L))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), AutomationsUiState())

    private data class Loaded(val rows: List<AutomationRow>, val otherAppsOn: Boolean, val inTrash: Int)

    private val _trashed = MutableStateFlow<TrashedAutomation?>(null)

    /** The automation just deleted, for the snackbar's Undo; null once offered. */
    val trashed: StateFlow<TrashedAutomation?> = _trashed.asStateFlow()

    private var token = 0L

    fun setEnabled(automation: Automation, enabled: Boolean) {
        viewModelScope.launchSafely("rules.enabled") {
            attempt {
                // Read again before the write: the copy on screen can be older than a scheduled run that has since stamped its last
                // run, and writing that copy back would make the run due again.
                val current = store.automation(automation.id) ?: return@attempt
                store.save(current.copy(enabled = enabled))
            }.onFailure { say(AutomationsMessage.CHANGE_FAILED) }
        }
    }

    fun setOtherApps(on: Boolean) {
        viewModelScope.launchSafely("rules.otherApps") {
            attempt { otherApps.setEnabled(on) }.onFailure { say(AutomationsMessage.CHANGE_FAILED) }
        }
    }

    /** Moves [automation] one place earlier (`-1`) or later (`+1`) in the order automations run. */
    fun move(automation: Automation, direction: Int) {
        viewModelScope.launchSafely("rules.move") {
            attempt {
                val ids = store.automations().map { it.id }.toMutableList()
                val from = ids.indexOf(automation.id)
                val to = from + direction
                if (from < 0 || to !in ids.indices) return@attempt
                ids.add(to, ids.removeAt(from))
                store.reorder(ids)
            }.onFailure { say(AutomationsMessage.CHANGE_FAILED) }
        }
    }

    /** Deletes [automation] at once (Y1 + Y2): it goes to Trash, and the snackbar holds Undo for 8 seconds. */
    fun delete(automation: Automation) {
        viewModelScope.launchSafely("rules.delete") {
            attempt {
                val item = trash.deleteAutomation(store, automation, store.indexOf(automation.id))
                _trashed.value = TrashedAutomation(item.id, automation.name)
            }.onFailure { say(AutomationsMessage.DELETE_FAILED) }
        }
    }

    /** The snackbar's Undo: a plain suspend call, so it still puts the automation back after the screen has gone. */
    suspend fun putBack(itemId: TrashItemId): Boolean = trash.putBack(itemId)

    fun undoOffered() {
        _trashed.value = null
    }

    /** "Run on…": the run screen, on [documentIds] when the list was opened with some, or a choice of recent documents. */
    fun run(automation: Automation, documentIds: List<String>) {
        navigator.goTo(RecipeRunSetupRoute(recipeId = automation.id.value, documentIds = documentIds))
    }

    fun openNew(runByHand: Boolean) = navigator.goTo(AutomationEditRoute(automationId = null, runByHand = runByHand))

    fun open(automation: Automation) = navigator.goTo(AutomationEditRoute(automationId = automation.id.value))

    fun openLog() = navigator.goTo(AutomationLogRoute)

    fun openOtherApps() = navigator.goTo(AutomationOtherAppsRoute)

    fun openTrash() = navigator.goTo(TrashRoute)

    /** Imports the text of a file the person picked: an automation file or a recipe file. Null when it could not be read. */
    fun import(text: String?) {
        viewModelScope.launchSafely("rules.import") {
            if (text == null) {
                say(AutomationsMessage.IMPORT_UNREADABLE)
                return@launchSafely
            }
            attempt {
                // Parsing an automation file is kept off the main thread (A11c-047).
                when (val checked = withContext(Dispatchers.Default) { library.check(text) }) {
                    is AutomationImport.Imported -> {
                        library.add(checked.automation)
                        local.update { it.copy(importProblems = emptyList()) }
                        say(AutomationsMessage.IMPORTED)
                    }

                    is AutomationImport.Rejected -> {
                        local.update { it.copy(importProblems = checked.problems) }
                        say(AutomationsMessage.IMPORT_REJECTED)
                    }
                }
            }.onFailure { say(AutomationsMessage.IMPORT_FAILED) }
        }
    }

    fun dismissProblems() = local.update { it.copy(importProblems = emptyList()) }

    /** Share as a file: the automation file, held until the screen has written it where the person chose. */
    fun export(automation: Automation) {
        viewModelScope.launchSafely("rules.export") {
            val text = attempt { withContext(Dispatchers.Default) { library.export(automation.id.value) } }.getOrNull()
            if (text == null) {
                say(AutomationsMessage.EXPORT_FAILED)
            } else {
                token++
                local.update { it.copy(pendingExport = PendingFile(token, fileNameOf(automation.name), text)) }
            }
        }
    }

    /** The screen has opened the save picker for the pending export [token]. */
    fun exportLaunched(token: Long) {
        local.update { it.copy(launchedExportToken = token) }
    }

    /** The save picker was closed without a file: nothing is written, and nothing is said (A11c-040). */
    fun exportCancelled() {
        local.update { it.copy(pendingExport = null) }
    }

    /** The screen has written, or failed to write, the pending export. */
    fun exportFinished(written: Boolean) {
        local.update { it.copy(pendingExport = null) }
        say(if (written) AutomationsMessage.EXPORTED else AutomationsMessage.EXPORT_FAILED)
    }

    fun messageShown() = local.update { it.copy(message = null) }

    private fun say(message: AutomationsMessage) {
        token++
        local.update { it.copy(message = message, messageToken = token) }
    }

    companion object {
        private const val STOP_AFTER_MILLIS = 5_000L

        /** How many log lines the "Ran 14 times" counts read. */
        private const val STATS_LOOKBACK = 500

        /** The file name an export suggests: the automation's name, with the characters a file name cannot hold replaced. */
        fun fileNameOf(name: String): String {
            val safe = name.trim().map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ') it else '-' }
                .joinToString("")
                .trim()
                .take(MAX_FILE_NAME)
                .ifEmpty { "automation" }
            return "$safe.json"
        }

        private const val MAX_FILE_NAME = 60
    }
}

/** What the sentence builder shows. [draft] is what the person has made, saved or not. */
data class AutomationEditorState(
    val loaded: Boolean = false,
    val missing: Boolean = false,
    val draft: AutomationDraft = AutomationDraft.blank(),
    val tags: List<Tag> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val destinations: List<String> = emptyList(),
    val categories: List<ExpenseCategory> = emptyList(),
    /** The names of the destination profiles, by their `profile:<id>` id, for the Share step's picker. */
    val profileNames: Map<String, String> = emptyMap(),
    /** Set after Preview: what the automation would do to the most recent documents. Null until asked. */
    val preview: DryRunReport? = null,
    val previewing: Boolean = false,
    /** Whether the draft's problems are shown: they appear after the first attempt to save. */
    val showProblems: Boolean = false,
    /** The numbers (from 1) of the file steps whose settings the step itself refuses. */
    val badSettings: List<Int> = emptyList(),
    /** Set while a save is being written, so a second tap on Save does not make a second automation. */
    val saving: Boolean = false,
    /** The last thing that did not work, said in words until the person changes the draft or tries again. */
    val failure: AutomationEditorFailure? = null,
)

/** What the sentence builder could not do. [LOAD] leaves the editor with nothing to edit, so it is shown in place of the draft. */
enum class AutomationEditorFailure { LOAD, PREVIEW, SAVE, DELETE }

/** Everything the sentence builder can ask for. */
sealed interface AutomationEditorAction {
    data class Name(val text: String) : AutomationEditorAction
    data class Trigger(val trigger: AutomationTrigger) : AutomationEditorAction
    data class AnyOf(val anyOf: Boolean) : AutomationEditorAction
    data class Stop(val stop: Boolean) : AutomationEditorAction
    data class Hold(val hold: Boolean) : AutomationEditorAction
    data class AddCondition(val kind: ConditionKind) : AutomationEditorAction
    data class ReplaceCondition(val index: Int, val condition: RuleCondition) : AutomationEditorAction
    data class RemoveCondition(val index: Int) : AutomationEditorAction
    data class AddStep(val kind: StepKind) : AutomationEditorAction
    data class ReplaceStep(val index: Int, val step: AutomationStep) : AutomationEditorAction
    data class RemoveStep(val index: Int) : AutomationEditorAction
    data class MoveStep(val index: Int, val up: Boolean) : AutomationEditorAction
    data object Preview : AutomationEditorAction

    /** Save automation. [fallbackName] is the sentence's text, which names an automation the person did not name. */
    data class Save(val fallbackName: String) : AutomationEditorAction
}

/**
 * The sentence builder (R.7, A2): one draft, edited in place, a preview over the most recent documents that writes nothing, and a
 * save that refuses a draft the engines could not run.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AutomationEditorViewModel(
    private val store: RuleStore,
    private val engine: RuleEngine,
    private val documents: DocumentRepository,
    private val tagRepository: TagRepository,
    private val folderRepository: FolderRepository,
    private val expenses: ExpenseRepository,
    private val profiles: DestinationProfileRepository,
    private val registry: RecipeStepRegistry,
    private val navigator: AppNavigator,
    private val trash: TrashRepository,
) : ViewModel() {
    private val state = MutableStateFlow(AutomationEditorState())
    val uiState: StateFlow<AutomationEditorState> = state.asStateFlow()

    private var started = false

    /**
     * Opens automation [id], or a new one for null. Calling it again does nothing, so a recomposition never resets the draft. [kept] is
     * the draft the screen kept in its saved state before a process death (R13b), which is opened in place of the stored one.
     */
    fun start(id: String?, runByHand: Boolean, kept: String? = null) {
        if (started) return
        started = true
        viewModelScope.launchSafely("rules.open") {
            attempt {
                val automation = id?.let { store.automation(AutomationId(it)) }
                val draft = kept?.let { draftFromKept(it, id) }
                    ?: automation?.let(AutomationDraft::of)
                    ?: AutomationDraft.blank(if (runByHand) AutomationTrigger.Manual else AutomationTrigger.Finished)
                state.value = state.value.copy(
                    loaded = true,
                    missing = id != null && automation == null,
                    draft = draft,
                    tags = tagRepository.observeAll().first(),
                    folders = folderRepository.observeAll().first(),
                    destinations = engine.offeredDestinations().sorted(),
                    categories = runCatching { expenses.observeCategories().first() }.getOrDefault(emptyList()),
                    profileNames = profiles.all().associate { DestinationIds.profile(it.id) to it.name },
                )
            }.onFailure {
                // A draft that could not be read is never shown as a blank one: saving it would make a second automation.
                state.update { it.copy(loaded = true, missing = false, failure = AutomationEditorFailure.LOAD) }
            }
        }
    }

    /** The settings a file step of [type] takes, in the order its fields are shown. */
    fun parametersOf(type: String): List<RecipeParameter> = registry.executorOrNull(type)?.parameters.orEmpty()

    fun onAction(action: AutomationEditorAction) {
        when (action) {
            is AutomationEditorAction.Name -> edit { copy(name = action.text) }
            is AutomationEditorAction.Trigger -> edit { copy(trigger = action.trigger) }
            is AutomationEditorAction.AnyOf -> edit { copy(anyOf = action.anyOf) }
            is AutomationEditorAction.Stop -> edit { copy(stopProcessing = action.stop) }
            is AutomationEditorAction.Hold -> edit { copy(holdWhenUnsure = action.hold) }
            is AutomationEditorAction.AddCondition -> edit { withCondition(action.kind) }
            is AutomationEditorAction.ReplaceCondition -> edit { replacingCondition(action.index, action.condition) }
            is AutomationEditorAction.RemoveCondition -> edit { removingCondition(action.index) }
            is AutomationEditorAction.AddStep -> edit { withStep(AutomationDraft.starter(action.kind, defaultsOf(action.kind))) }
            is AutomationEditorAction.ReplaceStep -> edit { replacingStep(action.index, action.step) }
            is AutomationEditorAction.RemoveStep -> edit { removingStep(action.index) }
            is AutomationEditorAction.MoveStep -> edit { movingStep(action.index, action.up) }
            AutomationEditorAction.Preview -> preview()
            is AutomationEditorAction.Save -> save(action.fallbackName)
        }
    }

    /** Plans the draft over the most recent documents. Writes nothing. A failed plan says so, and never stays on Previewing. */
    private fun preview() {
        val asked = state.value.draft
        state.update { it.copy(previewing = true, failure = null) }
        viewModelScope.launchSafely("rules.preview") {
            val report = attempt {
                val recent = documents.observeRecent(PREVIEW_DOCUMENTS).first().map { it.id }
                engine.dryRun(asked.toAutomation(now(), fallbackName = ""), recent)
            }
            state.update {
                // A draft edited while the plan ran is not shown with a plan of the draft it was before (A11c-037).
                val unchanged = it.draft == asked
                it.copy(
                    preview = if (unchanged) report.getOrNull() else null,
                    previewing = false,
                    failure = if (unchanged && report.isFailure) AutomationEditorFailure.PREVIEW else null,
                )
            }
        }
    }

    /** Saves the draft and leaves. A draft with a problem is not saved; the problems are shown instead. */
    private fun save(fallbackName: String) {
        val current = state.value
        // A save already in flight owns the draft: a second tap would give a new automation a second id and save it again.
        if (current.saving) return
        val automation = current.draft.toAutomation(now(), fallbackName)
        val bad = badSettingsOf(automation)
        if (!current.draft.canSave || bad.isNotEmpty()) {
            state.value = current.copy(showProblems = true, badSettings = bad)
            return
        }
        state.value = current.copy(saving = true, failure = null)
        viewModelScope.launchSafely("rules.save") {
            // A failed write frees the button again and says so, so the person can try once more; a written one leaves the screen.
            val written = attempt {
                // The stored copy is read now: its run stamp is the one to keep (A11c-038, A11c-039).
                val stored = current.draft.id?.let { store.automation(it) }
                store.save(keepingRunStamps(automation, stored, now()))
            }.isSuccess
            if (written) {
                navigator.back()
            } else {
                state.update { it.copy(saving = false, failure = AutomationEditorFailure.SAVE) }
            }
        }
    }

    /**
     * Deletes the automation the editor opened to Trash and leaves (Y1 + Y2). [onTrashed] gets its name and Trash item, so the
     * screen can offer Undo on the way out. A new automation has nothing to delete. A failed delete stays on the screen and says so.
     */
    fun delete(onTrashed: (name: String, itemId: TrashItemId) -> Unit = { _, _ -> }) {
        val id = state.value.draft.id ?: return
        viewModelScope.launchSafely("rules.editorDelete") {
            state.update { it.copy(failure = null) }
            val deleted = attempt {
                val automation = store.automation(id)
                if (automation != null) {
                    val item = trash.deleteAutomation(store, automation, store.indexOf(id))
                    onTrashed(automation.name, item.id)
                }
            }
            if (deleted.isSuccess) {
                navigator.back()
            } else {
                state.update { it.copy(failure = AutomationEditorFailure.DELETE) }
            }
        }
    }

    /** The snackbar's Undo after [delete]. */
    suspend fun putBack(itemId: TrashItemId): Boolean = trash.putBack(itemId)

    /** The numbers (from 1) of the file steps whose settings their step refuses, by the same check an import makes. */
    private fun badSettingsOf(automation: Automation): List<Int> =
        AutomationFileCodec.problemsOf(automation, registry).mapNotNull { problem ->
            when (problem) {
                is RecipeProblem.BadStepParams -> problem.index + 1
                is RecipeProblem.UnknownStep -> problem.index + 1
                else -> null
            }
        }.distinct()

    /** A new file step's settings: each setting's default, so the step starts as it would run. */
    private fun defaultsOf(kind: StepKind): JsonObject {
        val type = kind.fileType ?: return JsonObject(emptyMap())
        val defaults = parametersOf(type).mapNotNull { parameter -> parameter.default?.let { parameter.key to it } }
        return JsonObject(defaults.toMap<String, JsonPrimitive>())
    }

    /** Applies [change] to the draft. A change clears the preview, which was made from the draft before it, and any failure shown. */
    private fun edit(change: AutomationDraft.() -> AutomationDraft) {
        state.update { it.copy(draft = it.draft.change(), preview = null, badSettings = emptyList(), failure = null) }
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val PREVIEW_DOCUMENTS = 25
    }
}

/** What the log shows. */
data class AutomationLogState(
    val loading: Boolean = true,
    val lines: List<AutomationLogLine> = emptyList(),
    val profileNames: Map<String, String> = emptyMap(),
)

/** The one log (R.7): what each automation changed, with Undo and the held matches, and the runs that made copies. */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AutomationLogViewModel(
    store: RuleStore,
    history: RecipeRunHistory,
    private val engine: RuleEngine,
    profiles: DestinationProfileRepository,
    private val navigator: AppNavigator,
) : ViewModel() {
    val state: StateFlow<AutomationLogState> = combine(
        AutomationLog(store, history).observe(LOG_LIMIT),
        profiles.observeAll().map { saved -> saved.associate { DestinationIds.profile(it.id) to it.name } },
    ) { lines, names -> AutomationLogState(loading = false, lines = lines, profileNames = names) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MILLIS), AutomationLogState())

    /**
     * Undoes an applied entry. The result is handed to [onResult] so the screen can say what happened; a call that throws goes to
     * [onFailed] instead.
     */
    fun undo(entry: RuleLogEntry, onResult: (UndoResult) -> Unit = {}, onFailed: () -> Unit = {}) {
        if (!inFlight.add(entry.id)) return
        viewModelScope.launchSafely("rules.undo") {
            try {
                attempt { engine.undo(entry.id) }.onSuccess(onResult).onFailure { onFailed() }
            } finally {
                inFlight.remove(entry.id)
            }
        }
    }

    /** Runs a held entry's steps now. [onFailed] says it did not run. */
    fun apply(entry: RuleLogEntry, onFailed: () -> Unit = {}) {
        if (entry.status != RuleLogStatus.HELD || !inFlight.add(entry.id)) return
        viewModelScope.launchSafely("rules.apply") {
            try {
                attempt { engine.applyHeld(entry.id) }.onFailure { onFailed() }
            } finally {
                inFlight.remove(entry.id)
            }
        }
    }

    /** Drops a held entry without running it. [onFailed] says it was not dropped. */
    fun dismiss(entry: RuleLogEntry, onFailed: () -> Unit = {}) {
        if (entry.status != RuleLogStatus.HELD || !inFlight.add(entry.id)) return
        viewModelScope.launchSafely("rules.dismiss") {
            try {
                attempt { engine.dismissHeld(entry.id) }.onFailure { onFailed() }
            } finally {
                inFlight.remove(entry.id)
            }
        }
    }

    /**
     * The entries with a call in flight. A second tap on Undo, Apply or Dismiss for the same entry is ignored, so the engine is not
     * asked twice (A11c-043). Only the main thread touches it.
     */
    private val inFlight = mutableSetOf<Long>()

    fun openRun(runId: String) = navigator.goTo(RecipeRunRoute(runId = runId))

    private companion object {
        const val LOG_LIMIT = 200
        const val STOP_AFTER_MILLIS = 5_000L
    }
}
