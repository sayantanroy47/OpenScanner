// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.openscanner.feature.rules.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.domain.rules.DryRunOutcome
import app.openscanner.core.domain.rules.DryRunReport
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** The sentence builder, bound to its view model. The draft is opened once for [automationId]; recomposition never reopens it. */
@Composable
fun AutomationEditorDestination(
    automationId: String?,
    runByHand: Boolean,
    onBack: () -> Unit,
    onOtherApps: () -> Unit,
) {
    val viewModel = osViewModel<AutomationEditorViewModel>(key = "automation-edit-${automationId.orEmpty()}-$runByHand")
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // What the person has made so far, in the saved state: after a process death the editor opens it, not the stored automation (R13b).
    var kept by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(automationId) { viewModel.start(automationId, runByHand, kept) }
    LaunchedEffect(state.loaded, state.draft) { if (state.loaded) kept = keptDraftJson(state.draft) }
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    CompositionLocalProvider(LocalProfileNames provides state.profileNames) {
        AutomationEditorContent(
            isNew = automationId == null,
            state = state,
            parametersOf = viewModel::parametersOf,
            onAction = viewModel::onAction,
            onDelete = {
                // The editor closes as the automation goes to Trash; the Undo is offered on the screen behind it.
                viewModel.delete { name, itemId ->
                    undoHost?.showUndo(resources.getString(R.string.os_feature_rules_impl_deleted, snackbarName(name)), undoLabel) {
                        viewModel.putBack(itemId)
                    }
                }
            },
            onBack = onBack,
            onOtherApps = onOtherApps,
        )
    }
}

/** Which sheet the builder has open: each changeable word, and each step, opens its own. */
private sealed interface EditorSheet {
    data object Trigger : EditorSheet
    data class Condition(val index: Int) : EditorSheet
    data object AddCondition : EditorSheet
    data object StepList : EditorSheet
    data class Step(val index: Int) : EditorSheet
    data object Advanced : EditorSheet
}

/**
 * The sentence builder as drawn (A2): "When this happens" (the trigger and the conditions as chips, each opening its sheet), "Do
 * these steps" (a numbered list from the shared step list), Preview on recent documents, Advanced, and Save automation. Every change
 * goes out through [onAction], so a screenshot can draw any draft.
 */
@Composable
fun AutomationEditorContent(
    isNew: Boolean,
    state: AutomationEditorState,
    parametersOf: (String) -> List<RecipeParameter>,
    onAction: (AutomationEditorAction) -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    onOtherApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sheet by remember { mutableStateOf<EditorSheet?>(null) }
    val scroll = rememberScrollState()
    // A save that is refused shows its problems at the foot of the draft, where the person may not be looking: bring them into view (A11e).
    LaunchedEffect(state.showProblems, state.badSettings) {
        if (state.showProblems) scroll.animateScrollTo(scroll.maxValue)
    }
    val draft = state.draft
    val words = rememberSentenceWords(state.folders, state.tags, state.categories)
    val preview = draft.toAutomation(now = 0L, fallbackName = "")
    val sentence = AutomationSentence.render(preview, words)
    val fallbackName = SentenceFormat.text(sentence)
    OsScreen(
        title = stringResource(if (isNew) R.string.os_feature_rules_impl_editor_new else R.string.os_feature_rules_impl_editor_edit),
        onBack = onBack,
        padNavigationBar = false,
        titleStyle = MaterialTheme.typography.headlineSmall,
        modifier = modifier.fillMaxSize(),
        trailing = if (draft.id != null) {
            {
                OsMenuButton(contentDescription = stringResource(R.string.os_feature_rules_impl_editor_menu)) {
                    OsMenuItem(
                        label = stringResource(R.string.os_feature_rules_impl_delete),
                        onClick = onDelete,
                        icon = OsIcons.Delete,
                        danger = true,
                    )
                }
            }
        } else {
            null
        },
    ) { inner ->
        if (!state.loaded) {
            Column(inner.padding(horizontal = 18.dp)) { repeat(LOADING_ROWS) { OsSkeletonRow(leading = false) } }
            return@OsScreen
        }
        if (state.failure == AutomationEditorFailure.LOAD) {
            // Nothing to edit: the editor must not offer a blank draft, because saving it would make a second automation.
            OsEmptyState(
                title = stringResource(R.string.os_feature_rules_impl_load_failed_title),
                message = stringResource(R.string.os_feature_rules_impl_load_failed_message),
                modifier = inner.padding(24.dp),
            )
            return@OsScreen
        }
        if (state.missing) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_rules_impl_missing_title),
                message = stringResource(R.string.os_feature_rules_impl_missing_message),
                modifier = inner.padding(24.dp),
            )
            return@OsScreen
        }
        // The keyboard lifts the editor, so Save and the name being typed stay above it (N1).
        Box(inner.fillMaxSize().imePadding()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    // Past Save, which stands on the navigation bar: the 112 dp clear the button, this the bar under it (N1).
                    .navigationBarsPadding()
                    .padding(start = 18.dp, end = 18.dp, bottom = 112.dp),
            ) {
                SentenceText(sentence, Modifier.padding(top = 4.dp, bottom = 8.dp))
                when (state.failure) {
                    AutomationEditorFailure.SAVE -> Caption(stringResource(R.string.os_feature_rules_impl_save_failed))
                    AutomationEditorFailure.DELETE -> Caption(stringResource(R.string.os_feature_rules_impl_delete_failed))
                    AutomationEditorFailure.LOAD, AutomationEditorFailure.PREVIEW, null -> Unit
                }

                Eyebrow(stringResource(R.string.os_feature_rules_impl_when_this_happens))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OsChip(
                        text = SentenceFormat.text(AutomationSentence.trigger(draft.trigger, words)),
                        onClick = { sheet = EditorSheet.Trigger },
                        selected = true,
                    )
                    draft.conditions.forEachIndexed { index, condition ->
                        OsChip(
                            text = SentenceFormat.text(AutomationSentence.condition(condition, words)),
                            onClick = { sheet = EditorSheet.Condition(index) },
                        )
                    }
                    OsChip(
                        text = stringResource(R.string.os_feature_rules_impl_add_mentions),
                        onClick = {
                            onAction(AutomationEditorAction.AddCondition(ConditionKind.TEXT))
                            sheet = EditorSheet.Condition(draft.conditions.size)
                        },
                        leading = OsIcons.Add,
                    )
                    OsChip(
                        text = stringResource(R.string.os_feature_rules_impl_more_conditions),
                        onClick = { sheet = EditorSheet.AddCondition },
                        leading = OsIcons.Add,
                    )
                }
                if (draft.conditions.size > 1) {
                    FlowRow(
                        Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_match_all),
                            selected = !draft.anyOf,
                            onClick = { onAction(AutomationEditorAction.AnyOf(false)) },
                        )
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_match_any),
                            selected = draft.anyOf,
                            onClick = { onAction(AutomationEditorAction.AnyOf(true)) },
                        )
                    }
                }

                Eyebrow(stringResource(R.string.os_feature_rules_impl_do_these_steps))
                if (draft.makesCopies) Caption(stringResource(R.string.os_feature_rules_impl_copy_note))
                RowsCard {
                    draft.steps.forEachIndexed { index, step ->
                        StepRow(
                            number = index + 1,
                            title = stringResource(stepNameRes(StepKind.of(step))),
                            detail = stepDetail(step, state),
                            onClick = { sheet = EditorSheet.Step(index) },
                        )
                        OsDivider()
                    }
                    val offered = StepKind.offeredFor(draft.trigger)
                    OsListRow(
                        title = stringResource(R.string.os_feature_rules_impl_add_step),
                        subtitle = addStepSummary(offered),
                        leading = OsIcons.Add,
                        onClick = { sheet = EditorSheet.StepList },
                    )
                }

                RowsCard(Modifier.padding(top = 12.dp)) {
                    OsListRow(
                        title = stringResource(R.string.os_feature_rules_impl_preview),
                        subtitle = previewSummary(state.preview, state.previewing, state.failure == AutomationEditorFailure.PREVIEW),
                        leading = OsIcons.Search,
                        onClick = { onAction(AutomationEditorAction.Preview) },
                    )
                    OsDivider()
                    AdvancedRow(
                        inside = listOf(
                            stringResource(R.string.os_feature_rules_impl_advanced_name),
                            stringResource(R.string.os_feature_rules_impl_advanced_stop),
                            stringResource(R.string.os_feature_rules_impl_advanced_hold),
                        ),
                        onClick = { sheet = EditorSheet.Advanced },
                    )
                }
                state.preview?.let { PreviewLines(it) }

                if (state.showProblems && (draft.problems().isNotEmpty() || state.badSettings.isNotEmpty())) {
                    Eyebrow(stringResource(R.string.os_feature_rules_impl_problems))
                    draft.problems().forEach { Caption(problemLabel(it)) }
                    state.badSettings.forEach { Caption(stringResource(R.string.os_feature_rules_impl_problem_settings, it)) }
                }
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_rules_impl_save),
                onClick = { onAction(AutomationEditorAction.Save(fallbackName)) },
                enabled = !state.saving,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
            )
        }
    }

    when (val open = sheet) {
        null -> Unit

        EditorSheet.Trigger -> TriggerSheet(
            trigger = draft.trigger,
            onPick = { onAction(AutomationEditorAction.Trigger(it)) },
            onOtherApps = {
                sheet = null
                onOtherApps()
            },
            onDismiss = { sheet = null },
        )

        is EditorSheet.Condition -> draft.conditions.getOrNull(open.index)?.let { condition ->
            ConditionSheet(
                condition = condition,
                tags = state.tags,
                folders = state.folders,
                onChange = { onAction(AutomationEditorAction.ReplaceCondition(open.index, it)) },
                onRemove = {
                    onAction(AutomationEditorAction.RemoveCondition(open.index))
                    sheet = null
                },
                onDismiss = { sheet = null },
            )
        }

        EditorSheet.AddCondition -> OsBottomSheet(
            onDismiss = { sheet = null },
            title = stringResource(R.string.os_feature_rules_impl_more_conditions),
        ) {
            ConditionKind.entries.filter { it != ConditionKind.TEXT }.forEach { kind ->
                OsListRow(
                    title = stringResource(conditionKindRes(kind)),
                    onClick = {
                        onAction(AutomationEditorAction.AddCondition(kind))
                        sheet = EditorSheet.Condition(draft.conditions.size)
                    },
                )
            }
        }

        EditorSheet.StepList -> OsBottomSheet(
            onDismiss = { sheet = null },
            title = stringResource(R.string.os_feature_rules_impl_add_step),
            // The list scrolls on its own.
            scrollable = false,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                StepKind.offeredFor(draft.trigger).forEach { kind ->
                    OsListRow(
                        title = stringResource(stepNameRes(kind)),
                        subtitle = stringResource(stepAboutRes(kind)),
                        onClick = {
                            onAction(AutomationEditorAction.AddStep(kind))
                            sheet = EditorSheet.Step(draft.indexOfNewStep(kind))
                        },
                    )
                }
            }
        }

        is EditorSheet.Step -> draft.steps.getOrNull(open.index)?.let { step ->
            StepSheet(
                number = open.index + 1,
                step = step,
                state = state,
                parametersOf = parametersOf,
                // A move the run order would undo is the same draft, so its button is off, as a move past either end is.
                first = draft.movingStep(open.index, up = true) == draft,
                last = draft.movingStep(open.index, up = false) == draft,
                onChange = { onAction(AutomationEditorAction.ReplaceStep(open.index, it)) },
                onMove = { up ->
                    onAction(AutomationEditorAction.MoveStep(open.index, up))
                    sheet = EditorSheet.Step(if (up) open.index - 1 else open.index + 1)
                },
                onRemove = {
                    onAction(AutomationEditorAction.RemoveStep(open.index))
                    sheet = null
                },
                onDismiss = { sheet = null },
            )
        }

        EditorSheet.Advanced -> OsBottomSheet(
            onDismiss = { sheet = null },
            title = stringResource(app.openscanner.core.ui.R.string.os_core_ui_advanced),
        ) {
            OsTextField(
                value = draft.name,
                onValueChange = { onAction(AutomationEditorAction.Name(it)) },
                label = stringResource(R.string.os_feature_rules_impl_name_label),
                modifier = Modifier.padding(horizontal = 18.dp),
            )
            Caption(stringResource(R.string.os_feature_rules_impl_name_hint), Modifier.padding(horizontal = 18.dp))
            if (draft.trigger.isEvent || draft.trigger is AutomationTrigger.Scheduled) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_rules_impl_stop_title),
                    subtitle = stringResource(R.string.os_feature_rules_impl_stop_subtitle),
                    checked = draft.stopProcessing,
                    onCheckedChange = { onAction(AutomationEditorAction.Stop(it)) },
                )
            }
            OsSwitchRow(
                title = stringResource(R.string.os_feature_rules_impl_hold_title),
                subtitle = stringResource(R.string.os_feature_rules_impl_hold_subtitle),
                checked = draft.holdWhenUnsure,
                onCheckedChange = { onAction(AutomationEditorAction.Hold(it)) },
            )
        }
    }
}

/** The trigger's sheet: the six ways an automation starts. "Another app asks" opens that trigger's own screen. */
@Composable
private fun TriggerSheet(
    trigger: AutomationTrigger,
    onPick: (AutomationTrigger) -> Unit,
    onOtherApps: () -> Unit,
    onDismiss: () -> Unit,
) {
    // The choices scroll on their own.
    OsBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.os_feature_rules_impl_when_this_happens), scrollable = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_scanned),
                selected = trigger is AutomationTrigger.Scanned,
                onClick = { onPick(AutomationTrigger.Scanned((trigger as? AutomationTrigger.Scanned)?.mode)) },
            )
            if (trigger is AutomationTrigger.Scanned) {
                Chips(Modifier.padding(horizontal = 16.dp)) {
                    OsChip(
                        text = stringResource(R.string.os_feature_rules_impl_mode_any),
                        selected = trigger.mode == null,
                        onClick = { onPick(AutomationTrigger.Scanned(null)) },
                    )
                    OfferedSourceModes.forEach { mode ->
                        OsChip(
                            text = stringResource(typeLabelRes(sourceModeType(mode))),
                            selected = trigger.mode == mode,
                            onClick = { onPick(AutomationTrigger.Scanned(mode)) },
                        )
                    }
                }
            }
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_imported),
                selected = trigger == AutomationTrigger.Imported,
                onClick = { onPick(AutomationTrigger.Imported) },
            )
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_finished),
                subtitle = stringResource(R.string.os_feature_rules_impl_trigger_finished_about),
                selected = trigger == AutomationTrigger.Finished,
                onClick = { onPick(AutomationTrigger.Finished) },
            )
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_schedule),
                selected = trigger is AutomationTrigger.Scheduled,
                onClick = {
                    onPick(AutomationTrigger.Scheduled((trigger as? AutomationTrigger.Scheduled)?.every ?: OfferedCadences.last()))
                },
            )
            if (trigger is AutomationTrigger.Scheduled) {
                Chips(Modifier.padding(horizontal = 16.dp)) {
                    OfferedCadences.forEach { cadence ->
                        OsChip(
                            text = stringResource(cadenceLabelRes(cadence)),
                            selected = trigger.every == cadence,
                            onClick = { onPick(AutomationTrigger.Scheduled(cadence)) },
                        )
                    }
                }
            }
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_manual),
                subtitle = stringResource(R.string.os_feature_rules_impl_trigger_manual_about),
                selected = trigger == AutomationTrigger.Manual,
                onClick = { onPick(AutomationTrigger.Manual) },
            )
            Choice(
                title = stringResource(R.string.os_feature_rules_impl_trigger_other_apps),
                subtitle = stringResource(R.string.os_feature_rules_impl_trigger_other_apps_about),
                selected = false,
                onClick = onOtherApps,
            )
        }
    }
}

/** One condition's sheet: "it mentions …" first, the rest as their own editors; Remove takes it off the sentence. */
@Composable
private fun ConditionSheet(
    condition: RuleCondition,
    tags: List<Tag>,
    folders: List<Folder>,
    onChange: (RuleCondition) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(onDismiss = onDismiss, title = stringResource(conditionKindRes(conditionKind(condition)))) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            when (condition) {
                is RuleCondition.TextContains -> {
                    OsTextField(
                        value = condition.terms,
                        onValueChange = { onChange(condition.copy(terms = it)) },
                        label = stringResource(R.string.os_feature_rules_impl_hint_terms),
                    )
                    Chips(Modifier.padding(top = 8.dp)) {
                        listOf(TextMatcher.ANY_WORD, TextMatcher.ALL_WORDS, TextMatcher.EXACT_PHRASE, TextMatcher.FUZZY, TextMatcher.REGEX)
                            .forEach { matcher ->
                                OsChip(
                                    text = stringResource(matcherRes(matcher)),
                                    selected = condition.matcher == matcher,
                                    onClick = { onChange(condition.copy(matcher = matcher)) },
                                )
                            }
                    }
                    Caption(stringResource(R.string.os_feature_rules_impl_look_in))
                    Chips {
                        TextSubject.entries.forEach { subject ->
                            OsChip(
                                text = stringResource(subjectRes(subject)),
                                selected = condition.subject == subject,
                                onClick = { onChange(condition.copy(subject = subject)) },
                            )
                        }
                    }
                }

                is RuleCondition.DocumentTypeIs -> {
                    Chips {
                        OfferedDocumentTypes.forEach { type ->
                            OsChip(
                                text = stringResource(typeLabelRes(type)),
                                selected = condition.type == type,
                                onClick = { onChange(condition.copy(type = type)) },
                            )
                        }
                    }
                }

                is RuleCondition.FieldIs -> {
                    Chips {
                        OfferedFields.forEach { field ->
                            OsChip(
                                text = stringResource(fieldRes(field)),
                                selected = condition.field == field,
                                onClick = { onChange(condition.copy(field = field)) },
                            )
                        }
                    }
                    Chips(Modifier.padding(top = 8.dp)) {
                        OfferedOps.forEach { op ->
                            OsChip(
                                text = stringResource(opRes(op)),
                                selected = condition.op == op,
                                onClick = { onChange(condition.copy(op = op)) },
                            )
                        }
                    }
                    OsTextField(
                        value = condition.operand,
                        onValueChange = { onChange(condition.copy(operand = it)) },
                        label = stringResource(R.string.os_feature_rules_impl_hint_operand),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                is RuleCondition.HasTag -> {
                    if (tags.isEmpty()) Caption(stringResource(R.string.os_feature_rules_impl_no_tags_yet))
                    Chips {
                        tags.forEach { tag ->
                            OsChip(
                                text = tag.name,
                                selected = condition.tag == tag.id,
                                onClick = { onChange(condition.copy(tag = tag.id)) },
                            )
                        }
                    }
                    Chips(Modifier.padding(top = 8.dp)) {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_present),
                            selected = condition.present,
                            onClick = { onChange(condition.copy(present = true)) },
                        )
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_absent),
                            selected = !condition.present,
                            onClick = { onChange(condition.copy(present = false)) },
                        )
                    }
                }

                is RuleCondition.InFolder -> {
                    if (folders.isEmpty()) Caption(stringResource(R.string.os_feature_rules_impl_no_folders_yet))
                    Chips {
                        folders.forEach { folder ->
                            OsChip(
                                text = folder.name,
                                selected = condition.folder == folder.id,
                                onClick = { onChange(condition.copy(folder = folder.id)) },
                            )
                        }
                    }
                }

                is RuleCondition.PageCount -> {
                    Chips {
                        PageOps.forEach { op ->
                            OsChip(
                                text = stringResource(opRes(op)),
                                selected = condition.op == op,
                                onClick = { onChange(condition.copy(op = op)) },
                            )
                        }
                    }
                    // The field keeps what is typed, so it can be cleared to retype a number; only a count of pages is committed.
                    var countText by remember(condition.count) { mutableStateOf(condition.count.toString()) }
                    OsTextField(
                        value = countText,
                        onValueChange = { text ->
                            countText = text
                            text.toIntOrNull()?.takeIf { it >= 0 }?.let { onChange(condition.copy(count = it)) }
                        },
                        label = stringResource(R.string.os_feature_rules_impl_hint_pages),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                is RuleCondition.SourceModeIs -> {
                    Chips {
                        OfferedSourceModes.forEach { mode ->
                            OsChip(
                                text = stringResource(typeLabelRes(sourceModeType(mode))),
                                selected = condition.mode == mode,
                                onClick = { onChange(condition.copy(mode = mode)) },
                            )
                        }
                    }
                }

                is RuleCondition.Group -> {
                    Caption(
                        pluralStringResource(R.plurals.os_feature_rules_impl_group_kept, condition.items.size, condition.items.size),
                    )
                }
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_rules_impl_remove_condition),
                onClick = onRemove,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** One step's sheet: its settings, then Move earlier, Move later and Remove. */
@Composable
private fun StepSheet(
    number: Int,
    step: AutomationStep,
    state: AutomationEditorState,
    parametersOf: (String) -> List<RecipeParameter>,
    first: Boolean,
    last: Boolean,
    onChange: (AutomationStep) -> Unit,
    onMove: (up: Boolean) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_rules_impl_step_title, number, stringResource(stepNameRes(StepKind.of(step)))),
        // The step's fields scroll on their own.
        scrollable = false,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
        ) {
            when (step) {
                is AutomationStep.Rename -> {
                    OsTextField(
                        value = step.template,
                        onValueChange = { onChange(AutomationStep.Rename(it)) },
                        label = stringResource(R.string.os_feature_rules_impl_hint_template),
                    )
                    Caption(stringResource(R.string.os_feature_rules_impl_rename_reads, templateLabel(step.template)))
                    Chips {
                        RENAME_TOKENS.forEach { (token, text) ->
                            OsChip(
                                text = stringResource(tokenRes(token)),
                                onClick = { onChange(AutomationStep.Rename((step.template.trimEnd() + " " + text).trim())) },
                                leading = OsIcons.Add,
                            )
                        }
                    }
                }

                is AutomationStep.MoveToFolder -> {
                    Chips {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_move_top_level),
                            selected = step.folder == null,
                            onClick = { onChange(AutomationStep.MoveToFolder(null)) },
                        )
                        state.folders.forEach { folder ->
                            OsChip(
                                text = folder.name,
                                selected = step.folder == folder.id,
                                onClick = { onChange(AutomationStep.MoveToFolder(folder.id)) },
                            )
                        }
                    }
                }

                is AutomationStep.AddTags -> {
                    TagToggles(state.tags, step.tags) { onChange(AutomationStep.AddTags(it)) }
                }

                is AutomationStep.RemoveTags -> {
                    TagToggles(state.tags, step.tags) { onChange(AutomationStep.RemoveTags(it)) }
                }

                is AutomationStep.SetColor -> {
                    Chips {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_colour_none),
                            selected = step.color == null,
                            onClick = { onChange(AutomationStep.SetColor(null)) },
                        )
                        OfferedColors.forEach { colour: DocumentColor ->
                            OsChip(
                                text = stringResource(colourRes(colour)),
                                selected = step.color == colour,
                                onClick = { onChange(AutomationStep.SetColor(colour)) },
                            )
                        }
                    }
                }

                is AutomationStep.SetPinned -> {
                    Chips {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_pin_on),
                            selected = step.pinned,
                            onClick = { onChange(AutomationStep.SetPinned(true)) },
                        )
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_pin_off),
                            selected = !step.pinned,
                            onClick = { onChange(AutomationStep.SetPinned(false)) },
                        )
                    }
                }

                is AutomationStep.SendTo -> {
                    if (state.destinations.isEmpty()) Caption(stringResource(R.string.os_feature_rules_impl_no_destinations))
                    Chips {
                        state.destinations.forEach { id ->
                            OsChip(
                                text = destinationLabel(id),
                                selected = step.destinationId == id,
                                onClick = { onChange(AutomationStep.SendTo(id)) },
                            )
                        }
                    }
                }

                AutomationStep.ReadTotals -> {
                    Caption(stringResource(R.string.os_feature_rules_impl_step_about_read_totals))
                }

                is AutomationStep.AddToExpenses -> {
                    CategoryChoices(state.categories, step.categoryId) {
                        onChange(AutomationStep.AddToExpenses(it))
                    }
                }

                is AutomationStep.FileStep -> {
                    StepKind.of(step)?.let { Caption(stringResource(stepAboutRes(it))) }
                    if (StepKind.of(step) == StepKind.PROTECT) Caption(stringResource(R.string.os_feature_rules_impl_protect_note))
                    FileStepFields(step, parametersOf(step.type), onChange)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_rules_impl_step_earlier),
                    onClick = { onMove(true) },
                    enabled = !first,
                )
                OsTextButton(text = stringResource(R.string.os_feature_rules_impl_step_later), onClick = { onMove(false) }, enabled = !last)
            }
            OsTextButton(text = stringResource(R.string.os_feature_rules_impl_remove_step), onClick = onRemove)
        }
    }
}

/** A file step's settings, one field each, as its step declares them; every change is written straight into the step. */
@Composable
private fun FileStepFields(step: AutomationStep.FileStep, parameters: List<RecipeParameter>, onChange: (AutomationStep) -> Unit) {
    val values = FileStepValues.valuesOf(parameters, step.params)
    fun set(key: String, value: String) {
        onChange(step.copy(params = FileStepValues.paramsOf(parameters, values + (key to value))))
    }
    parameters.forEach { parameter ->
        val value = values[parameter.key].orEmpty()
        val label = stringResource(paramLabelRes(parameter.key))
        when (parameter.kind) {
            RecipeParameterKind.FLAG -> {
                OsSwitchRow(
                    title = label,
                    checked = value == FileStepValues.TRUE,
                    onCheckedChange = { set(parameter.key, it.toString()) },
                )
            }

            RecipeParameterKind.CHOICE -> {
                Caption(label)
                Chips {
                    parameter.options.forEach { option ->
                        OsChip(
                            text = stringResource(choiceLabelRes(option)),
                            selected = option == value,
                            onClick = { set(parameter.key, option) },
                        )
                    }
                }
            }

            RecipeParameterKind.NUMBER -> {
                OsTextField(
                    value = value,
                    onValueChange = { set(parameter.key, it) },
                    label = label,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            RecipeParameterKind.TEXT -> {
                OsTextField(
                    value = value,
                    onValueChange = { set(parameter.key, it) },
                    label = label,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CategoryChoices(categories: List<ExpenseCategory>, chosen: ExpenseCategoryId?, onPick: (ExpenseCategoryId?) -> Unit) {
    Chips {
        OsChip(
            text = stringResource(R.string.os_feature_rules_impl_category_none),
            selected = chosen == null,
            onClick = { onPick(null) },
        )
        categories.forEach { category ->
            OsChip(text = category.name, selected = chosen == category.id, onClick = { onPick(category.id) })
        }
    }
}

@Composable
private fun TagToggles(tags: List<Tag>, chosen: List<TagId>, onChange: (List<TagId>) -> Unit) {
    if (tags.isEmpty()) Caption(stringResource(R.string.os_feature_rules_impl_no_tags_yet))
    Chips {
        tags.forEach { tag ->
            val on = tag.id in chosen
            OsChip(text = tag.name, selected = on, onClick = { onChange(if (on) chosen - tag.id else chosen + tag.id) })
        }
    }
}

/** A step on the numbered list: its number in a circle, its name and what it is set to. */
@Composable
private fun StepRow(number: Int, title: String, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.os_feature_rules_impl_change_step), onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(OsTheme.colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = number.toString(), color = OsTheme.colors.ink, style = MaterialTheme.typography.labelLarge)
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(text = title, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
            if (!detail.isNullOrBlank()) {
                Text(text = detail, color = OsTheme.colors.inkFaint, style = MaterialTheme.typography.bodySmall)
            }
        }
        Icon(OsIcons.ChevronRight, contentDescription = null, tint = OsTheme.colors.inkFaint, modifier = Modifier.size(20.dp))
    }
}

/** What a step is set to, for the second line of its row. */
@Composable
private fun stepDetail(step: AutomationStep, state: AutomationEditorState): String? = when (step) {
    is AutomationStep.Rename -> {
        templateLabel(step.template)
    }

    // A folder or tag the step still names, but that was deleted, says so: it is not shown as the top level or left out (A11e).
    is AutomationStep.MoveToFolder -> {
        when (val folder = step.folder) {
            null -> stringResource(R.string.os_feature_rules_impl_move_top_level)
            else -> state.folders.firstOrNull { it.id == folder }?.name ?: stringResource(R.string.os_feature_rules_impl_folder_gone)
        }
    }

    is AutomationStep.AddTags -> {
        step.tags.map { id ->
            state.tags.firstOrNull { it.id == id }?.name ?: stringResource(R.string.os_feature_rules_impl_tag_gone)
        }.joinToString(", ")
    }

    is AutomationStep.RemoveTags -> {
        step.tags.map { id ->
            state.tags.firstOrNull { it.id == id }?.name ?: stringResource(R.string.os_feature_rules_impl_tag_gone)
        }.joinToString(", ")
    }

    is AutomationStep.SetColor -> {
        step.color?.let { stringResource(colourRes(it)) }
            ?: stringResource(R.string.os_feature_rules_impl_colour_none)
    }

    is AutomationStep.SetPinned -> {
        stringResource(if (step.pinned) R.string.os_feature_rules_impl_pin_on else R.string.os_feature_rules_impl_pin_off)
    }

    is AutomationStep.SendTo -> {
        if (step.destinationId.isBlank()) null else destinationLabel(step.destinationId)
    }

    AutomationStep.ReadTotals -> {
        stringResource(R.string.os_feature_rules_impl_read_totals_detail)
    }

    is AutomationStep.AddToExpenses -> {
        step.categoryId?.let { id -> state.categories.firstOrNull { it.id == id }?.name }
            ?: stringResource(R.string.os_feature_rules_impl_category_none)
    }

    is AutomationStep.FileStep -> {
        null
    }
}

/** "Rename, tag, make smaller, protect, share and 9 more": what the step list offers for this trigger. */
@Composable
private fun addStepSummary(offered: List<StepKind>): String {
    val shown = offered.take(SUMMARY_NAMES).map { stringResource(stepNameRes(it)) }
    val more = offered.size - shown.size
    return if (more > 0) {
        pluralStringResource(R.plurals.os_feature_rules_impl_add_step_more, more, shown.joinToString(", "), more)
    } else {
        shown.joinToString(", ")
    }
}

/** "3 of 5 would match. Nothing changes.", or what Preview does before it has run. */
@Composable
private fun previewSummary(report: DryRunReport?, previewing: Boolean, failed: Boolean): String = when {
    previewing -> stringResource(R.string.os_feature_rules_impl_previewing)

    failed -> stringResource(R.string.os_feature_rules_impl_preview_failed)

    report == null -> stringResource(R.string.os_feature_rules_impl_preview_hint)

    report.lines.isEmpty() -> stringResource(R.string.os_feature_rules_impl_preview_none)

    else -> pluralStringResource(
        R.plurals.os_feature_rules_impl_preview_result,
        report.lines.size,
        report.acting + report.held,
        report.lines.size,
    )
}

/** What the automation would do to each recent document. Nothing has changed when it is drawn. */
@Composable
private fun PreviewLines(report: DryRunReport) {
    Column(Modifier.padding(top = 8.dp)) {
        report.lines.filter { it.outcome != DryRunOutcome.NO_MATCH }.forEach { line ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(
                    text = line.title.ifBlank { stringResource(R.string.os_feature_rules_impl_outcome_missing) },
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                )
                Caption(outcomeLabel(line.outcome))
                line.steps.forEach { Caption(plannedLabel(it)) }
            }
        }
    }
}

/** A row of choices from the sheet's list, with a check on the chosen one. */
@Composable
private fun Choice(title: String, selected: Boolean, onClick: () -> Unit, subtitle: String? = null) {
    OsListRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = if (selected) {
            {
                Icon(
                    OsIcons.Check,
                    contentDescription = stringResource(R.string.os_feature_rules_impl_chosen),
                    tint = OsTheme.colors.accent,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun RowsCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape),
    ) { content() }
}

@Composable
private fun Chips(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun Eyebrow(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = AppType.sectionHeader,
        modifier = Modifier.padding(top = 18.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier.widthIn(max = 640.dp).padding(vertical = 4.dp),
    )
}

private fun conditionKind(condition: RuleCondition): ConditionKind = when (condition) {
    is RuleCondition.DocumentTypeIs -> ConditionKind.TYPE
    is RuleCondition.TextContains -> ConditionKind.TEXT
    is RuleCondition.FieldIs -> ConditionKind.FIELD
    is RuleCondition.HasTag -> ConditionKind.TAG
    is RuleCondition.InFolder -> ConditionKind.FOLDER
    is RuleCondition.PageCount -> ConditionKind.PAGES
    is RuleCondition.SourceModeIs -> ConditionKind.MODE
    is RuleCondition.Group -> ConditionKind.TYPE
}

private fun conditionKindRes(kind: ConditionKind): Int = when (kind) {
    ConditionKind.TEXT -> R.string.os_feature_rules_impl_kind_text
    ConditionKind.TYPE -> R.string.os_feature_rules_impl_kind_type
    ConditionKind.FIELD -> R.string.os_feature_rules_impl_kind_field
    ConditionKind.TAG -> R.string.os_feature_rules_impl_kind_tag
    ConditionKind.FOLDER -> R.string.os_feature_rules_impl_kind_folder
    ConditionKind.PAGES -> R.string.os_feature_rules_impl_kind_pages
    ConditionKind.MODE -> R.string.os_feature_rules_impl_kind_mode
}

private fun subjectRes(subject: TextSubject): Int = when (subject) {
    TextSubject.TEXT -> R.string.os_feature_rules_impl_subject_text
    TextSubject.TITLE -> R.string.os_feature_rules_impl_subject_title
    TextSubject.ISSUER -> R.string.os_feature_rules_impl_subject_issuer
}

/** The naming tokens a Rename step can add, as chips: the token's name and the text it adds to the template. */
private val RENAME_TOKENS: List<Pair<String, String>> = listOf(
    "date" to "{date:yyyy-MM-dd}",
    "issuer" to "{issuer}",
    "title" to "{title}",
    "firstline" to "{firstline}",
    "type" to "{type}",
    "counter" to "{counter}",
)

private const val LOADING_ROWS = 4
private const val SUMMARY_NAMES = 5

/** The text fields of a file step's settings, and back (the editor holds a half-typed value as text until it is right). */
internal object FileStepValues {
    const val TRUE: String = "true"

    /** The field text of each setting from a step's settings; a missing setting takes its default. */
    fun valuesOf(parameters: List<RecipeParameter>, params: JsonObject): Map<String, String> = parameters.associate { parameter ->
        val primitive = params[parameter.key] as? JsonPrimitive
        val text = when (parameter.kind) {
            RecipeParameterKind.FLAG -> (primitive?.booleanOrNull ?: (parameter.default?.booleanOrNull ?: false)).toString()
            else -> primitive?.contentOrNull ?: parameter.default?.contentOrNull.orEmpty()
        }
        parameter.key to text
    }

    /** The settings from the fields' text. A blank field that is not required is left out, so the step uses its default. */
    fun paramsOf(parameters: List<RecipeParameter>, values: Map<String, String>): JsonObject {
        val entries = parameters.mapNotNull { parameter ->
            val text = values[parameter.key].orEmpty()
            when {
                parameter.kind == RecipeParameterKind.FLAG -> {
                    parameter.key to JsonPrimitive(text == TRUE)
                }

                text.isBlank() && !parameter.required -> {
                    null
                }

                parameter.kind == RecipeParameterKind.NUMBER -> {
                    parameter.key to (text.trim().toIntOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text))
                }

                else -> {
                    parameter.key to JsonPrimitive(text)
                }
            }
        }
        return JsonObject(entries.toMap())
    }
}
