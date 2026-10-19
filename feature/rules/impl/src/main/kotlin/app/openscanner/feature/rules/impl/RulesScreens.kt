// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.openscanner.feature.rules.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsGap
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.OsSpringSwitch
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.rules.DryRunOutcome
import app.openscanner.core.domain.rules.DryRunReport
import app.openscanner.core.domain.rules.PlannedStep
import app.openscanner.core.domain.rules.SkipReason
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Folder
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.OsSettingsSectionFrame
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The rules list as drawn: a stateless view over the rules, so a screenshot can show any list (FR-WFL-001). */
@Composable
fun RulesListContent(
    title: String,
    rules: List<Rule>,
    onEnabled: (Rule, Boolean) -> Unit,
    onMove: (Rule, Int) -> Unit,
    onEdit: (Rule) -> Unit,
    onDelete: (Rule) -> Unit,
    onNew: () -> Unit,
    onLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OsSettingsSectionFrame(
        title = title,
        modifier = modifier,
        subtitle = stringResource(R.string.os_feature_rules_impl_section_subtitle),
        art = app.openscanner.core.designsystem.component.PaperCutArt.TEXT,
    ) {
        if (rules.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_rules_impl_list_empty_title),
                message = stringResource(R.string.os_feature_rules_impl_list_empty_message),
            )
        }
        rules.forEachIndexed { index, rule ->
            OsListRow(
                title = rule.name,
                subtitle = triggerLabel(rule.trigger) + " · " + actionsSummary(rule.actions),
                onClick = { onEdit(rule) },
                trailing = {
                    OsSpringSwitch(
                        checked = rule.enabled,
                        onCheckedChange = { onEnabled(rule, it) },
                    )
                },
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsIconButton(
                    icon = OsIcons.ChevronUp,
                    contentDescription = stringResource(R.string.os_feature_rules_impl_list_move_up),
                    onClick = { onMove(rule, -1) },
                    enabled = index > 0,
                )
                OsIconButton(
                    icon = OsIcons.ChevronDown,
                    contentDescription = stringResource(R.string.os_feature_rules_impl_list_move_down),
                    onClick = { onMove(rule, 1) },
                    enabled = index < rules.lastIndex,
                )
                OsIconButton(
                    icon = OsIcons.Edit,
                    contentDescription = stringResource(R.string.os_feature_rules_impl_list_edit),
                    onClick = { onEdit(rule) },
                )
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_rules_impl_list_delete),
                    onClick = { onDelete(rule) },
                )
            }
            OsDivider()
        }
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OsPrimaryButton(text = stringResource(R.string.os_feature_rules_impl_list_new), onClick = onNew, icon = OsIcons.Add)
            OsSecondaryButton(text = stringResource(R.string.os_feature_rules_impl_list_log), onClick = onLog)
        }
    }
}

/**
 * The rule editor as drawn (FR-WFL-001, FR-WFL-002). Every change goes out through [onAction]; the screen keeps no state of its own,
 * so a screenshot can draw any draft.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RuleEditorScreen(
    ruleId: String?,
    state: RuleEditorState,
    onAction: (RuleEditorAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OsScreen(
        title = stringResource(
            if (ruleId == null) R.string.os_feature_rules_impl_editor_title_new else R.string.os_feature_rules_impl_editor_title_edit,
        ),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_rules_impl_editor_back),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(contentModifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val draft = state.draft
            OsTextField(
                value = draft.name,
                onValueChange = { onAction(RuleEditorAction.Name(it)) },
                label = stringResource(R.string.os_feature_rules_impl_editor_name),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )

            SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_when))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_trigger_finished),
                    selected = draft.trigger == RuleTrigger.Finished,
                    onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Finished)) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_trigger_captured),
                    selected = draft.trigger is RuleTrigger.Captured,
                    onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Captured())) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_trigger_imported),
                    selected = draft.trigger == RuleTrigger.Imported,
                    onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Imported)) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_trigger_scheduled_short),
                    selected = draft.trigger is RuleTrigger.Scheduled,
                    onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Scheduled())) },
                )
            }
            when (val trigger = draft.trigger) {
                is RuleTrigger.Captured -> {
                    Caption(stringResource(R.string.os_feature_rules_impl_trigger_mode))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OsChip(
                            text = stringResource(R.string.os_feature_rules_impl_mode_any),
                            selected = trigger.mode == null,
                            onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Captured(null))) },
                        )
                        OfferedSourceModes.forEach { mode ->
                            OsChip(
                                text = documentTypeLabel(sourceModeType(mode)),
                                selected = trigger.mode == mode,
                                onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Captured(mode))) },
                            )
                        }
                    }
                }

                is RuleTrigger.Scheduled -> {
                    Caption(stringResource(R.string.os_feature_rules_impl_trigger_how_often))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OfferedCadences.forEach { cadence ->
                            OsChip(
                                text = cadenceLabel(cadence),
                                selected = trigger.every == cadence,
                                onClick = { onAction(RuleEditorAction.Trigger(RuleTrigger.Scheduled(cadence))) },
                            )
                        }
                    }
                }

                else -> Unit
            }

            SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_only_when))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_editor_match_all),
                    selected = !draft.anyOf,
                    onClick = { onAction(RuleEditorAction.AnyOf(false)) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_rules_impl_editor_match_any),
                    selected = draft.anyOf,
                    onClick = { onAction(RuleEditorAction.AnyOf(true)) },
                )
            }
            if (draft.conditions.isEmpty()) {
                Caption(stringResource(R.string.os_feature_rules_impl_editor_no_conditions))
            }
            draft.conditions.forEachIndexed { index, condition ->
                ConditionEditor(
                    condition = condition,
                    tags = state.tags,
                    folders = state.folders,
                    onChange = { onAction(RuleEditorAction.ReplaceCondition(index, it)) },
                    onRemove = { onAction(RuleEditorAction.RemoveCondition(index)) },
                )
                OsDivider()
            }
            Caption(stringResource(R.string.os_feature_rules_impl_editor_add_condition))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConditionKind.entries.forEach { kind ->
                    OsChip(
                        text = conditionKindLabel(kind),
                        onClick = { onAction(RuleEditorAction.AddCondition(kind)) },
                        leading = OsIcons.Add,
                    )
                }
            }

            SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_then))
            if (draft.actions.isEmpty()) {
                Caption(stringResource(R.string.os_feature_rules_impl_editor_no_actions))
            }
            draft.actions.forEachIndexed { index, action ->
                ActionEditor(
                    action = action,
                    tags = state.tags,
                    folders = state.folders,
                    destinations = state.destinations,
                    onChange = { onAction(RuleEditorAction.ReplaceAction(index, it)) },
                    onRemove = { onAction(RuleEditorAction.RemoveAction(index)) },
                )
                OsDivider()
            }
            Caption(stringResource(R.string.os_feature_rules_impl_editor_add_action))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionKind.entries.forEach { kind ->
                    OsChip(
                        text = actionKindLabel(kind),
                        onClick = { onAction(RuleEditorAction.AddAction(kind)) },
                        leading = OsIcons.Add,
                    )
                }
            }

            SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_options))
            OsSwitchRow(
                title = stringResource(R.string.os_feature_rules_impl_editor_stop),
                subtitle = stringResource(R.string.os_feature_rules_impl_editor_stop_subtitle),
                checked = draft.stopProcessing,
                onCheckedChange = { onAction(RuleEditorAction.Stop(it)) },
            )
            OsSwitchRow(
                title = stringResource(R.string.os_feature_rules_impl_editor_hold),
                subtitle = stringResource(R.string.os_feature_rules_impl_editor_hold_subtitle),
                checked = draft.holdWhenUnsure,
                onCheckedChange = { onAction(RuleEditorAction.Hold(it)) },
            )

            if (state.showProblems && draft.problems().isNotEmpty()) {
                SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_problems))
                draft.problems().forEach { problem ->
                    Caption(problemLabel(problem))
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_rules_impl_editor_preview),
                    onClick = { onAction(RuleEditorAction.Preview) },
                )
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_rules_impl_editor_save),
                    onClick = { onAction(RuleEditorAction.Save) },
                )
            }
            if (draft.id != null) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_rules_impl_editor_delete),
                    onClick = { onAction(RuleEditorAction.Delete) },
                    color = OsTheme.colors.ink,
                )
            }

            state.preview?.let { PreviewBlock(it) }
            OsGap(steps = 12)
        }
    }
}

/** The preview: what the draft would do to the recent documents. Nothing has changed when it is drawn (FR-WFL-001 dry run). */
@Composable
private fun PreviewBlock(report: DryRunReport) {
    SectionTitle(stringResource(R.string.os_feature_rules_impl_editor_preview_title))
    Caption(stringResource(R.string.os_feature_rules_impl_editor_preview_hint))
    if (report.lines.isEmpty()) {
        Caption(stringResource(R.string.os_feature_rules_impl_editor_preview_none))
    }
    report.lines.forEach { line ->
        val title = line.title.ifBlank { stringResource(R.string.os_feature_rules_impl_outcome_missing) }
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(text = title, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
            Caption(outcomeLabel(line.outcome))
            line.steps.forEach { step -> Caption("· " + stepLabel(step)) }
        }
    }
}

/** The rule log as drawn: what each rule did, newest first, with the undo and the held matches (FR-WFL-001). */
@Composable
fun RuleLogScreen(
    entries: List<RuleLogEntry>,
    onUndo: (RuleLogEntry) -> Unit,
    onApply: (RuleLogEntry) -> Unit,
    onDismiss: (RuleLogEntry) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OsScreen(
        title = stringResource(R.string.os_feature_rules_impl_log_title),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_rules_impl_editor_back),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        if (entries.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_rules_impl_log_empty_title),
                message = stringResource(R.string.os_feature_rules_impl_log_empty_message),
                modifier = contentModifier.padding(16.dp),
            )
        } else {
            LazyColumn(contentModifier) {
                items(items = entries, key = { it.id }) { entry ->
                    LogRow(entry = entry, onUndo = { onUndo(entry) }, onApply = { onApply(entry) }, onDismiss = { onDismiss(entry) })
                    OsDivider()
                }
            }
        }
    }
}

@Composable
private fun LogRow(entry: RuleLogEntry, onUndo: () -> Unit, onApply: () -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            text = entry.ruleName + " · " + entry.documentTitle,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Caption(statusLabel(entry.status) + " · " + formatTime(entry.at))
        entry.changes.forEach { change -> Caption("· " + changeLabel(change)) }
        if (entry.status == RuleLogStatus.HELD) {
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_apply), onClick = onApply)
                OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_dismiss), onClick = onDismiss)
            }
        } else if (entry.undoable) {
            OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_undo), onClick = onUndo)
        }
    }
}

@Composable
private fun ConditionEditor(
    condition: RuleCondition,
    tags: List<Tag>,
    folders: List<Folder>,
    onChange: (RuleCondition) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = conditionKindLabel(conditionKind(condition)),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(end = 8.dp),
            )
            OsIconButton(
                icon = OsIcons.Remove,
                contentDescription = stringResource(R.string.os_feature_rules_impl_editor_remove_condition),
                onClick = onRemove,
            )
        }
        when (condition) {
            is RuleCondition.DocumentTypeIs -> Choices(OfferedDocumentTypes, condition.type, { documentTypeLabel(it) }) {
                onChange(condition.copy(type = it))
            }

            is RuleCondition.TextContains -> {
                Choices(TextMatcher.entries, condition.matcher, { matcherLabel(it) }) { onChange(condition.copy(matcher = it)) }
                Choices(TextSubject.entries, condition.subject, { subjectLabel(it) }) { onChange(condition.copy(subject = it)) }
                OsTextField(
                    value = condition.terms,
                    onValueChange = { onChange(condition.copy(terms = it)) },
                    label = stringResource(R.string.os_feature_rules_impl_hint_terms),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }

            is RuleCondition.FieldIs -> {
                Choices(OfferedFields, condition.field, { fieldLabel(it) }) { onChange(condition.copy(field = it)) }
                Choices(OfferedOps, condition.op, { opLabel(it) }) { onChange(condition.copy(op = it)) }
                OsTextField(
                    value = condition.operand,
                    onValueChange = { onChange(condition.copy(operand = it)) },
                    label = stringResource(R.string.os_feature_rules_impl_hint_operand),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }

            is RuleCondition.HasTag -> {
                Choices(tags, tags.firstOrNull { it.id == condition.tag }, { it.name }) { onChange(condition.copy(tag = it.id)) }
                Choices(listOf(true, false), condition.present, { presenceLabel(it) }) { onChange(condition.copy(present = it)) }
            }

            is RuleCondition.InFolder -> Choices(folders, folders.firstOrNull { it.id == condition.folder }, { it.name }) {
                onChange(condition.copy(folder = it.id))
            }

            is RuleCondition.PageCount -> {
                Choices(PAGE_OPS, condition.op, { opLabel(it) }) { onChange(condition.copy(op = it)) }
                OsTextField(
                    value = condition.count.toString(),
                    onValueChange = { text -> text.toIntOrNull()?.let { onChange(condition.copy(count = it)) } },
                    label = stringResource(R.string.os_feature_rules_impl_hint_pages),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }

            is RuleCondition.SourceModeIs -> Choices(OfferedSourceModes, condition.mode, { documentTypeLabel(sourceModeType(it)) }) {
                onChange(condition.copy(mode = it))
            }

            is RuleCondition.Group -> Caption(stringResource(R.string.os_feature_rules_impl_group_nested, condition.items.size))
        }
    }
}

@Composable
private fun ActionEditor(
    action: RuleAction,
    tags: List<Tag>,
    folders: List<Folder>,
    destinations: List<String>,
    onChange: (RuleAction) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = actionKindLabel(actionKind(action)),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(end = 8.dp),
            )
            OsIconButton(
                icon = OsIcons.Remove,
                contentDescription = stringResource(R.string.os_feature_rules_impl_editor_remove_action),
                onClick = onRemove,
            )
        }
        when (action) {
            is RuleAction.Rename -> OsTextField(
                value = action.template,
                onValueChange = { onChange(RuleAction.Rename(it)) },
                label = stringResource(R.string.os_feature_rules_impl_hint_template),
                modifier = Modifier.fillMaxWidth(),
            )

            is RuleAction.MoveToFolder -> Choices(
                items = folders,
                selected = folders.firstOrNull { it.id == action.folder },
                label = { it.name },
                topLevel = { onChange(RuleAction.MoveToFolder(null)) },
                topLevelSelected = action.folder == null,
                onPick = { onChange(RuleAction.MoveToFolder(it.id)) },
            )

            is RuleAction.AddTags -> TagToggles(tags, action.tags) { onChange(RuleAction.AddTags(it)) }
            is RuleAction.RemoveTags -> TagToggles(tags, action.tags) { onChange(RuleAction.RemoveTags(it)) }

            is RuleAction.SetColor -> Choices(OfferedColors, action.color, { colorLabel(it) }) { onChange(RuleAction.SetColor(it)) }

            is RuleAction.SetPinned -> Choices(listOf(true, false), action.pinned, { if (it) pinOnLabel() else pinOffLabel() }) {
                onChange(RuleAction.SetPinned(it))
            }

            is RuleAction.SendTo -> FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                destinations.forEach { id ->
                    OsChip(
                        text = destinationLabel(id),
                        selected = action.destinationId == id,
                        onClick = { onChange(RuleAction.SendTo(id)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TagToggles(tags: List<Tag>, chosen: List<app.openscanner.core.model.TagId>, onChange: (List<app.openscanner.core.model.TagId>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tags.forEach { tag ->
            val on = tag.id in chosen
            OsChip(
                text = tag.name,
                selected = on,
                onClick = { onChange(if (on) chosen - tag.id else chosen + tag.id) },
            )
        }
    }
}

/** A row of single-choice chips over [items]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(
    items: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    onPick: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            OsChip(text = label(item), selected = item == selected, onClick = { onPick(item) })
        }
    }
}

/** Single choice with a first chip for "none" (a top level, or no colour). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(
    items: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    topLevel: () -> Unit,
    topLevelSelected: Boolean,
    onPick: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsChip(text = stringResource(R.string.os_feature_rules_impl_move_top), selected = topLevelSelected, onClick = topLevel)
        items.forEach { item ->
            OsChip(text = label(item), selected = item == selected, onClick = { onPick(item) })
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    OsSectionHeader(text = text, modifier = Modifier.padding(start = 0.dp, end = 0.dp, top = 16.dp, bottom = 8.dp))
}

@Composable
private fun Caption(text: String) {
    if (text.isEmpty()) return
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

// ---------------------------------------------------------------- labels

/** The summary of a rule's trigger, in words. */
@Composable
fun triggerLabel(trigger: RuleTrigger): String = when (trigger) {
    RuleTrigger.Finished -> stringResource(R.string.os_feature_rules_impl_trigger_finished)
    is RuleTrigger.Captured -> stringResource(R.string.os_feature_rules_impl_trigger_captured)
    RuleTrigger.Imported -> stringResource(R.string.os_feature_rules_impl_trigger_imported)
    is RuleTrigger.Scheduled -> stringResource(R.string.os_feature_rules_impl_trigger_scheduled, cadenceLabel(trigger.every))
}

/** The names of a rule's actions, joined, for the list. `map` is inline, so the composable label can be read inside it. */
@Composable
private fun actionsSummary(actions: List<RuleAction>): String =
    actions.map { actionKindLabel(actionKind(it)) }.joinToString(", ")

@Composable
private fun cadenceLabel(cadence: Cadence): String = when (cadence) {
    Cadence.DAILY -> stringResource(R.string.os_feature_rules_impl_cadence_daily)
    Cadence.WEEKLY -> stringResource(R.string.os_feature_rules_impl_cadence_weekly)
    Cadence.MONTHLY -> stringResource(R.string.os_feature_rules_impl_cadence_monthly)
}

@Composable
private fun conditionKindLabel(kind: ConditionKind): String = when (kind) {
    ConditionKind.TYPE -> stringResource(R.string.os_feature_rules_impl_kind_type)
    ConditionKind.TEXT -> stringResource(R.string.os_feature_rules_impl_kind_text)
    ConditionKind.FIELD -> stringResource(R.string.os_feature_rules_impl_kind_field)
    ConditionKind.TAG -> stringResource(R.string.os_feature_rules_impl_kind_tag)
    ConditionKind.FOLDER -> stringResource(R.string.os_feature_rules_impl_kind_folder)
    ConditionKind.PAGES -> stringResource(R.string.os_feature_rules_impl_kind_pages)
    ConditionKind.MODE -> stringResource(R.string.os_feature_rules_impl_kind_mode)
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

@Composable
private fun actionKindLabel(kind: ActionKind): String = when (kind) {
    ActionKind.RENAME -> stringResource(R.string.os_feature_rules_impl_action_rename)
    ActionKind.MOVE -> stringResource(R.string.os_feature_rules_impl_action_move)
    ActionKind.ADD_TAG -> stringResource(R.string.os_feature_rules_impl_action_add_tag)
    ActionKind.REMOVE_TAG -> stringResource(R.string.os_feature_rules_impl_action_remove_tag)
    ActionKind.COLOR -> stringResource(R.string.os_feature_rules_impl_action_color)
    ActionKind.PIN -> stringResource(R.string.os_feature_rules_impl_action_pin)
    ActionKind.SEND -> stringResource(R.string.os_feature_rules_impl_action_send)
}

private fun actionKind(action: RuleAction): ActionKind = when (action) {
    is RuleAction.Rename -> ActionKind.RENAME
    is RuleAction.MoveToFolder -> ActionKind.MOVE
    is RuleAction.AddTags -> ActionKind.ADD_TAG
    is RuleAction.RemoveTags -> ActionKind.REMOVE_TAG
    is RuleAction.SetColor -> ActionKind.COLOR
    is RuleAction.SetPinned -> ActionKind.PIN
    is RuleAction.SendTo -> ActionKind.SEND
}

@Composable
private fun documentTypeLabel(type: DocumentType): String = when (type) {
    DocumentType.RECEIPT -> stringResource(R.string.os_feature_rules_impl_type_receipt)
    DocumentType.DOCUMENT -> stringResource(R.string.os_feature_rules_impl_type_document)
    DocumentType.ID_CARD -> stringResource(R.string.os_feature_rules_impl_type_id_card)
    DocumentType.PASSPORT -> stringResource(R.string.os_feature_rules_impl_type_passport)
    DocumentType.BUSINESS_CARD -> stringResource(R.string.os_feature_rules_impl_type_business_card)
    DocumentType.BOOK -> stringResource(R.string.os_feature_rules_impl_type_book)
    DocumentType.WHITEBOARD -> stringResource(R.string.os_feature_rules_impl_type_whiteboard)
    DocumentType.TABLE -> stringResource(R.string.os_feature_rules_impl_type_table)
    DocumentType.PHOTO -> stringResource(R.string.os_feature_rules_impl_type_photo)
    DocumentType.BARCODE -> stringResource(R.string.os_feature_rules_impl_type_barcode)
    DocumentType.UNKNOWN, DocumentType.EVIDENCE -> stringResource(R.string.os_feature_rules_impl_type_document)
}

/** The document type a capture mode produces, for its label. */
private fun sourceModeType(mode: SourceMode): DocumentType = when (mode) {
    SourceMode.RECEIPT -> DocumentType.RECEIPT
    SourceMode.ID_CARD -> DocumentType.ID_CARD
    SourceMode.PASSPORT -> DocumentType.PASSPORT
    SourceMode.BUSINESS_CARD -> DocumentType.BUSINESS_CARD
    SourceMode.BOOK -> DocumentType.BOOK
    SourceMode.WHITEBOARD -> DocumentType.WHITEBOARD
    SourceMode.TABLE -> DocumentType.TABLE
    SourceMode.PHOTO -> DocumentType.PHOTO
    SourceMode.BARCODE -> DocumentType.BARCODE
    else -> DocumentType.DOCUMENT
}

@Composable
private fun matcherLabel(matcher: TextMatcher): String = when (matcher) {
    TextMatcher.ANY_WORD -> stringResource(R.string.os_feature_rules_impl_matcher_any)
    TextMatcher.ALL_WORDS -> stringResource(R.string.os_feature_rules_impl_matcher_all)
    TextMatcher.EXACT_PHRASE -> stringResource(R.string.os_feature_rules_impl_matcher_phrase)
    TextMatcher.REGEX -> stringResource(R.string.os_feature_rules_impl_matcher_regex)
    TextMatcher.FUZZY -> stringResource(R.string.os_feature_rules_impl_matcher_fuzzy)
}

@Composable
private fun subjectLabel(subject: TextSubject): String = when (subject) {
    TextSubject.TEXT -> stringResource(R.string.os_feature_rules_impl_subject_text)
    TextSubject.TITLE -> stringResource(R.string.os_feature_rules_impl_subject_title)
    TextSubject.ISSUER -> stringResource(R.string.os_feature_rules_impl_subject_issuer)
}

@Composable
private fun fieldLabel(field: String): String = when (field) {
    "DATE" -> stringResource(R.string.os_feature_rules_impl_field_date)
    "ISSUER" -> stringResource(R.string.os_feature_rules_impl_field_issuer)
    "AMOUNT" -> stringResource(R.string.os_feature_rules_impl_field_total)
    else -> stringResource(R.string.os_feature_rules_impl_field_title)
}

@Composable
private fun opLabel(op: CompareOp): String = when (op) {
    CompareOp.EQUALS -> stringResource(R.string.os_feature_rules_impl_op_equals)
    CompareOp.NOT_EQUALS -> stringResource(R.string.os_feature_rules_impl_op_not_equals)
    CompareOp.BEFORE -> stringResource(R.string.os_feature_rules_impl_op_before)
    CompareOp.AFTER -> stringResource(R.string.os_feature_rules_impl_op_after)
    CompareOp.CONTAINS -> stringResource(R.string.os_feature_rules_impl_op_contains)
    CompareOp.LESS_THAN -> stringResource(R.string.os_feature_rules_impl_op_less)
    CompareOp.AT_MOST -> stringResource(R.string.os_feature_rules_impl_op_at_most)
    CompareOp.GREATER_THAN -> stringResource(R.string.os_feature_rules_impl_op_greater)
    CompareOp.AT_LEAST -> stringResource(R.string.os_feature_rules_impl_op_at_least)
}

@Composable
private fun presenceLabel(present: Boolean): String =
    if (present) stringResource(R.string.os_feature_rules_impl_present) else stringResource(R.string.os_feature_rules_impl_absent)

@Composable
private fun colorLabel(color: DocumentColor): String = when (color) {
    DocumentColor.SAFFRON -> stringResource(R.string.os_feature_rules_impl_color_saffron)
    DocumentColor.CLAY -> stringResource(R.string.os_feature_rules_impl_color_clay)
    DocumentColor.SAGE -> stringResource(R.string.os_feature_rules_impl_color_sage)
    DocumentColor.SLATE -> stringResource(R.string.os_feature_rules_impl_color_slate)
    DocumentColor.PLUM -> stringResource(R.string.os_feature_rules_impl_color_plum)
}

@Composable
private fun pinOnLabel(): String = stringResource(R.string.os_feature_rules_impl_pin_on)

@Composable
private fun pinOffLabel(): String = stringResource(R.string.os_feature_rules_impl_pin_off)

/**
 * The names of the destination profiles, by their `profile:<id>` id, provided by the screens that show a rule's "Send to" (M7 phase 7.1).
 * A profile that was deleted has no name here, and is shown as removed.
 */
internal val LocalProfileNames = compositionLocalOf<Map<String, String>> { emptyMap() }

@Composable
private fun destinationLabel(id: String): String {
    if (DestinationIds.profileIdOf(id) != null) {
        return LocalProfileNames.current[id] ?: stringResource(R.string.os_feature_rules_impl_destination_profile_missing)
    }
    return when (id) {
        "folder" -> stringResource(R.string.os_feature_rules_impl_destination_folder)
        "email", "email-self" -> stringResource(R.string.os_feature_rules_impl_destination_email)
        "drive" -> stringResource(R.string.os_feature_rules_impl_destination_drive)
        "onedrive" -> stringResource(R.string.os_feature_rules_impl_destination_onedrive)
        "sharepoint" -> stringResource(R.string.os_feature_rules_impl_destination_sharepoint)
        "onenote" -> stringResource(R.string.os_feature_rules_impl_destination_onenote)
        "dropbox" -> stringResource(R.string.os_feature_rules_impl_destination_dropbox)
        "box" -> stringResource(R.string.os_feature_rules_impl_destination_box)
        "google-docs" -> stringResource(R.string.os_feature_rules_impl_destination_google_docs)
        "google-sheets" -> stringResource(R.string.os_feature_rules_impl_destination_google_sheets)
        "notion" -> stringResource(R.string.os_feature_rules_impl_destination_notion)
        "slack" -> stringResource(R.string.os_feature_rules_impl_destination_slack)
        "obsidian" -> stringResource(R.string.os_feature_rules_impl_destination_obsidian)
        // A destination added later and not named here yet: its id, rather than nothing.
        else -> id
    }
}

@Composable
private fun problemLabel(problem: DraftProblem): String = when (problem) {
    DraftProblem.NAME_MISSING -> stringResource(R.string.os_feature_rules_impl_problem_name)
    DraftProblem.NO_ACTIONS -> stringResource(R.string.os_feature_rules_impl_problem_no_actions)
    DraftProblem.TERMS_MISSING -> stringResource(R.string.os_feature_rules_impl_problem_terms)
    DraftProblem.REGEX_INVALID -> stringResource(R.string.os_feature_rules_impl_problem_regex)
    DraftProblem.OPERAND_MISSING -> stringResource(R.string.os_feature_rules_impl_problem_operand)
    DraftProblem.OPERAND_NOT_DATE -> stringResource(R.string.os_feature_rules_impl_problem_operand_date)
    DraftProblem.OPERAND_NOT_NUMBER -> stringResource(R.string.os_feature_rules_impl_problem_operand_number)
    DraftProblem.NO_TAG_CHOSEN -> stringResource(R.string.os_feature_rules_impl_problem_tag)
    DraftProblem.NO_FOLDER_CHOSEN -> stringResource(R.string.os_feature_rules_impl_problem_folder)
    DraftProblem.TEMPLATE_PROBLEM -> stringResource(R.string.os_feature_rules_impl_problem_template)
    DraftProblem.NO_TAGS -> stringResource(R.string.os_feature_rules_impl_problem_no_tags)
    DraftProblem.NO_DESTINATION -> stringResource(R.string.os_feature_rules_impl_problem_destination)
}

@Composable
private fun outcomeLabel(outcome: DryRunOutcome): String = when (outcome) {
    DryRunOutcome.ACTS -> stringResource(R.string.os_feature_rules_impl_outcome_acts)
    DryRunOutcome.HELD_FOR_REVIEW -> stringResource(R.string.os_feature_rules_impl_outcome_held)
    DryRunOutcome.UNSURE_SKIPPED -> stringResource(R.string.os_feature_rules_impl_outcome_unsure)
    DryRunOutcome.NO_MATCH -> stringResource(R.string.os_feature_rules_impl_outcome_no_match)
    DryRunOutcome.MISSING -> stringResource(R.string.os_feature_rules_impl_outcome_missing)
}

@Composable
private fun stepLabel(step: PlannedStep): String = when (step) {
    is PlannedStep.Move -> stringResource(R.string.os_feature_rules_impl_step_move)
    is PlannedStep.Rename -> stringResource(R.string.os_feature_rules_impl_step_rename, step.to)
    is PlannedStep.AddTags -> stringResource(R.string.os_feature_rules_impl_step_add_tags)
    is PlannedStep.RemoveTags -> stringResource(R.string.os_feature_rules_impl_step_remove_tags)
    is PlannedStep.SetColor -> stringResource(R.string.os_feature_rules_impl_step_color)
    is PlannedStep.SetPinned -> if (step.to) pinOnLabel() else pinOffLabel()
    is PlannedStep.Send -> stringResource(R.string.os_feature_rules_impl_step_send, destinationLabel(step.destinationId))
    is PlannedStep.Unchanged -> stringResource(R.string.os_feature_rules_impl_step_unchanged)
    is PlannedStep.Skipped -> stringResource(R.string.os_feature_rules_impl_step_skipped, skipLabel(step.reason))
}

@Composable
private fun skipLabel(reason: SkipReason): String = when (reason) {
    SkipReason.TITLE_LOCKED -> stringResource(R.string.os_feature_rules_impl_skip_title_locked)
    SkipReason.NAME_EMPTY -> stringResource(R.string.os_feature_rules_impl_skip_name_empty)
    SkipReason.FOLDER_MISSING -> stringResource(R.string.os_feature_rules_impl_skip_folder)
    SkipReason.DESTINATION_UNAVAILABLE -> stringResource(R.string.os_feature_rules_impl_skip_destination)
}

@Composable
private fun statusLabel(status: RuleLogStatus): String = when (status) {
    RuleLogStatus.APPLIED -> stringResource(R.string.os_feature_rules_impl_log_status_applied)
    RuleLogStatus.HELD -> stringResource(R.string.os_feature_rules_impl_log_status_held)
    RuleLogStatus.DISMISSED -> stringResource(R.string.os_feature_rules_impl_log_status_dismissed)
    RuleLogStatus.UNDONE -> stringResource(R.string.os_feature_rules_impl_log_status_undone)
}

@Composable
private fun changeLabel(change: RuleChange): String = when (change) {
    is RuleChange.FolderSet -> stringResource(R.string.os_feature_rules_impl_change_moved)
    is RuleChange.PinSet -> if (change.after) pinOnLabel() else pinOffLabel()
    is RuleChange.ColorSet -> stringResource(R.string.os_feature_rules_impl_change_color)
    is RuleChange.TitleSet -> stringResource(R.string.os_feature_rules_impl_change_renamed, change.after)
    is RuleChange.TagsAdded -> stringResource(R.string.os_feature_rules_impl_change_tagged)
    is RuleChange.TagsRemoved -> stringResource(R.string.os_feature_rules_impl_change_untagged)
    is RuleChange.Sent -> stringResource(R.string.os_feature_rules_impl_change_sent, destinationLabel(change.destinationId))
    is RuleChange.Skipped -> stringResource(R.string.os_feature_rules_impl_change_skipped, skipLabel(runCatching { SkipReason.valueOf(change.reason) }.getOrDefault(SkipReason.NAME_EMPTY)))
}

private fun formatTime(epochMillis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))

/** The comparisons a page-count condition offers: counts compare with these, and a date or text order does not apply. */
private val PAGE_OPS: List<CompareOp> = listOf(
    CompareOp.EQUALS,
    CompareOp.AT_LEAST,
    CompareOp.AT_MOST,
    CompareOp.LESS_THAN,
    CompareOp.GREATER_THAN,
)
