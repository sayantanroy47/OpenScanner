// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.FormDesignProblem
import app.openscanner.engine.pdf.forms.FormDesignWarning

/** The most of the page the property panel takes, so the page stays in view above it. */
private val PANEL_MAX_HEIGHT: Dp = 360.dp

/**
 * The property panel of the field that is open (M4 4.2, FR-FRM-006): its name and tooltip, the properties its kind has, the scripts of a
 * text or choice field, and the reasons it cannot be saved yet. Apply adds a new field or saves the changes to an existing one.
 */
@Composable
internal fun FieldPanel(
    draft: FieldDraft,
    problems: List<FormDesignProblem>,
    warnings: List<FormDesignWarning>,
    onEdit: (FieldDraft) -> Unit,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = PANEL_MAX_HEIGHT)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(if (draft.id == 0) R.string.os_feature_formdesigner_impl_panel_new else R.string.os_feature_formdesigner_impl_panel_edit),
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        PanelText(R.string.os_feature_formdesigner_impl_panel_name, draft.name) { onEdit(draft.copy(name = it)) }
        PanelText(R.string.os_feature_formdesigner_impl_panel_tooltip, draft.tooltip) { onEdit(draft.copy(tooltip = it)) }
        when (draft.kind) {
            FormDesignKind.TEXT -> {
                PanelText(R.string.os_feature_formdesigner_impl_panel_default, draft.defaultValue) { onEdit(draft.copy(defaultValue = it)) }
                PanelText(R.string.os_feature_formdesigner_impl_panel_max_length, draft.maxLength) { onEdit(draft.copy(maxLength = it)) }
                PanelSwitch(R.string.os_feature_formdesigner_impl_panel_multiline, draft.multiline) {
                    onEdit(draft.copy(multiline = it))
                }
                PanelSwitch(R.string.os_feature_formdesigner_impl_panel_password, draft.password) { onEdit(draft.copy(password = it)) }
                PanelSwitch(R.string.os_feature_formdesigner_impl_panel_comb, draft.comb) { onEdit(draft.copy(comb = it)) }
            }

            FormDesignKind.COMBO_BOX -> {
                PanelText(R.string.os_feature_formdesigner_impl_panel_options, draft.options, singleLine = false) {
                    onEdit(draft.copy(options = it))
                }
                PanelSwitch(R.string.os_feature_formdesigner_impl_panel_editable, draft.editableChoice) {
                    onEdit(draft.copy(editableChoice = it))
                }
            }

            FormDesignKind.LIST_BOX -> {
                PanelText(R.string.os_feature_formdesigner_impl_panel_options, draft.options, singleLine = false) {
                    onEdit(draft.copy(options = it))
                }
                PanelSwitch(R.string.os_feature_formdesigner_impl_panel_multi_select, draft.multiSelect) {
                    onEdit(draft.copy(multiSelect = it))
                }
            }

            FormDesignKind.CHECKBOX -> PanelText(R.string.os_feature_formdesigner_impl_panel_on_state, draft.onState) {
                onEdit(draft.copy(onState = it))
            }

            FormDesignKind.RADIO_GROUP, FormDesignKind.PUSH_BUTTON, FormDesignKind.SIGNATURE -> Unit
        }
        PanelSwitch(R.string.os_feature_formdesigner_impl_panel_required, draft.required) { onEdit(draft.copy(required = it)) }
        PanelSwitch(R.string.os_feature_formdesigner_impl_panel_read_only, draft.readOnly) { onEdit(draft.copy(readOnly = it)) }
        if (draft.kind == FormDesignKind.TEXT || draft.kind == FormDesignKind.COMBO_BOX || draft.kind == FormDesignKind.LIST_BOX) {
            Text(
                text = stringResource(R.string.os_feature_formdesigner_impl_panel_scripts),
                style = MaterialTheme.typography.labelLarge,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 8.dp),
            )
            PanelText(R.string.os_feature_formdesigner_impl_panel_keystroke, draft.keystroke) { onEdit(draft.copy(keystroke = it)) }
            PanelText(R.string.os_feature_formdesigner_impl_panel_format, draft.format) { onEdit(draft.copy(format = it)) }
            PanelText(R.string.os_feature_formdesigner_impl_panel_validate, draft.validate) { onEdit(draft.copy(validate = it)) }
            PanelText(R.string.os_feature_formdesigner_impl_panel_calculate, draft.calculate) { onEdit(draft.copy(calculate = it)) }
        }
        warnings.forEach { warning ->
            Text(
                text = stringResource(warningRes(warning)),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.warning,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        problems.forEach { problem ->
            Text(
                text = stringResource(problemRes(problem)),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OsPrimaryButton(
                text = stringResource(
                    if (draft.id == 0) R.string.os_feature_formdesigner_impl_panel_add else R.string.os_feature_formdesigner_impl_panel_save,
                ),
                onClick = { onAction(FormDesignerAction.ApplyDraft) },
                modifier = Modifier.weight(1f),
            )
            if (draft.id != 0) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_formdesigner_impl_panel_delete),
                    onClick = { onAction(FormDesignerAction.DeleteSelected) },
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_panel_cancel),
                onClick = { onAction(FormDesignerAction.CancelDraft) },
            )
        }
    }
}

@Composable
private fun PanelText(labelRes: Int, value: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    OsTextField(
        value = value,
        onValueChange = onChange,
        label = stringResource(labelRes),
        singleLine = singleLine,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun PanelSwitch(labelRes: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    OsSwitchRow(
        title = stringResource(labelRes),
        checked = checked,
        onCheckedChange = onChange,
    )
}

/** The sheet over the page: the tab order, the calculation order, or the proposed fields. */
@Composable
internal fun SheetContent(
    state: FormDesignerUiState,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state.sheet) {
        DesignSheet.NONE -> Unit

        DesignSheet.TAB_ORDER -> OrderSheet(
            title = stringResource(R.string.os_feature_formdesigner_impl_tab_order_title),
            hint = stringResource(R.string.os_feature_formdesigner_impl_tab_order_hint),
            rows = state.orderRows,
            sortable = true,
            busy = state.busy,
            onAction = onAction,
            modifier = modifier,
        )

        DesignSheet.CALCULATION -> OrderSheet(
            title = stringResource(R.string.os_feature_formdesigner_impl_calc_title),
            hint = stringResource(R.string.os_feature_formdesigner_impl_calc_hint),
            rows = state.orderRows,
            sortable = false,
            busy = state.busy,
            onAction = onAction,
            modifier = modifier,
        )

        DesignSheet.PROPOSALS -> ProposalSheet(rows = state.proposals, onAction = onAction, modifier = modifier)
    }
}

/** A list of fields in an order, with each one moved up or down, and the order saved as one change. */
@Composable
private fun OrderSheet(
    title: String,
    hint: String,
    rows: List<PdfFormField>,
    sortable: Boolean,
    busy: Boolean,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        item(key = "header") {
            OsSectionHeader(text = title)
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        itemsIndexed(rows, key = { index, row -> "$index-${row.id}" }) { index, row ->
            OsListRow(
                title = row.name,
                subtitle = row.tooltip.ifEmpty { null },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OsIconButton(
                            icon = OsIcons.ChevronUp,
                            contentDescription = stringResource(R.string.os_feature_formdesigner_impl_move_up),
                            onClick = { onAction(FormDesignerAction.MoveOrderRow(index, -1)) },
                            enabled = index > 0 && !busy,
                        )
                        OsIconButton(
                            icon = OsIcons.ChevronDown,
                            contentDescription = stringResource(R.string.os_feature_formdesigner_impl_move_down),
                            onClick = { onAction(FormDesignerAction.MoveOrderRow(index, 1)) },
                            enabled = index < rows.lastIndex && !busy,
                        )
                    }
                },
            )
        }
        item(key = "actions") {
            if (sortable) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_formdesigner_impl_sort_position),
                    onClick = { onAction(FormDesignerAction.SortOrderByPosition) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_save_order),
                onClick = { onAction(FormDesignerAction.SaveOrder) },
                enabled = rows.isNotEmpty() && !busy,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_close_sheet),
                onClick = { onAction(FormDesignerAction.CloseSheet) },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** The fields the detector proposes for the page, each one kept or not, and added in one step. */
@Composable
private fun ProposalSheet(
    rows: List<ProposalRow>,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = rows.count { it.selected }
    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        item(key = "header") {
            OsSectionHeader(text = stringResource(R.string.os_feature_formdesigner_impl_proposals_title))
            Text(
                text = stringResource(R.string.os_feature_formdesigner_impl_proposals_hint),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        itemsIndexed(rows, key = { index, row -> "$index-${row.proposal.page}-${row.proposal.name}" }) { index, row ->
            val kind = stringResource(kindRes(row.proposal.kind))
            val likelihood = stringResource(likelihoodRes(FormDesignerModel.likelihood(row.proposal.confidence)))
            OsSwitchRow(
                title = row.proposal.label.ifEmpty { row.proposal.name },
                subtitle = "$kind · $likelihood",
                checked = row.selected,
                onCheckedChange = { onAction(FormDesignerAction.SetProposal(index, it)) },
            )
        }
        item(key = "actions") {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_add_selected, selected),
                onClick = { onAction(FormDesignerAction.AddProposals) },
                enabled = selected > 0,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_close_sheet),
                onClick = { onAction(FormDesignerAction.CloseSheet) },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** The name of a palette tool. */
internal fun toolRes(tool: DesignTool): Int = when (tool) {
    DesignTool.SELECT -> R.string.os_feature_formdesigner_impl_tool_select
    DesignTool.TEXT -> R.string.os_feature_formdesigner_impl_tool_text
    DesignTool.MULTILINE -> R.string.os_feature_formdesigner_impl_tool_multiline
    DesignTool.DATE -> R.string.os_feature_formdesigner_impl_tool_date
    DesignTool.CHECKBOX -> R.string.os_feature_formdesigner_impl_tool_checkbox
    DesignTool.RADIO -> R.string.os_feature_formdesigner_impl_tool_radio
    DesignTool.COMBO -> R.string.os_feature_formdesigner_impl_tool_combo
    DesignTool.LIST -> R.string.os_feature_formdesigner_impl_tool_list
    DesignTool.BUTTON -> R.string.os_feature_formdesigner_impl_tool_button
    DesignTool.SIGNATURE -> R.string.os_feature_formdesigner_impl_tool_signature
}

/** The name of a field kind, as a proposal shows it. */
internal fun kindRes(kind: FormDesignKind): Int = when (kind) {
    FormDesignKind.TEXT -> R.string.os_feature_formdesigner_impl_tool_text
    FormDesignKind.CHECKBOX -> R.string.os_feature_formdesigner_impl_tool_checkbox
    FormDesignKind.RADIO_GROUP -> R.string.os_feature_formdesigner_impl_tool_radio
    FormDesignKind.COMBO_BOX -> R.string.os_feature_formdesigner_impl_tool_combo
    FormDesignKind.LIST_BOX -> R.string.os_feature_formdesigner_impl_tool_list
    FormDesignKind.PUSH_BUTTON -> R.string.os_feature_formdesigner_impl_tool_button
    FormDesignKind.SIGNATURE -> R.string.os_feature_formdesigner_impl_tool_signature
}

internal fun likelihoodRes(likelihood: Likelihood): Int = when (likelihood) {
    Likelihood.LIKELY -> R.string.os_feature_formdesigner_impl_likely
    Likelihood.POSSIBLE -> R.string.os_feature_formdesigner_impl_possible
}

/** The sentence for a reason a field cannot be saved yet. */
internal fun problemRes(problem: FormDesignProblem): Int = when (problem) {
    FormDesignProblem.NAME_EMPTY -> R.string.os_feature_formdesigner_impl_problem_name_empty
    FormDesignProblem.NAME_TOO_LONG -> R.string.os_feature_formdesigner_impl_problem_name_too_long
    FormDesignProblem.NAME_HAS_DOT -> R.string.os_feature_formdesigner_impl_problem_name_dot
    FormDesignProblem.NAME_TAKEN -> R.string.os_feature_formdesigner_impl_problem_name_taken
    FormDesignProblem.TOO_SMALL -> R.string.os_feature_formdesigner_impl_problem_too_small
    FormDesignProblem.OUTSIDE_PAGE -> R.string.os_feature_formdesigner_impl_problem_outside
    FormDesignProblem.MAX_LENGTH_NEGATIVE -> R.string.os_feature_formdesigner_impl_problem_max_length
    FormDesignProblem.COMB_NEEDS_LENGTH -> R.string.os_feature_formdesigner_impl_problem_comb_length
    FormDesignProblem.COMB_AND_MULTILINE -> R.string.os_feature_formdesigner_impl_problem_comb_multiline
    FormDesignProblem.MULTILINE_AND_PASSWORD -> R.string.os_feature_formdesigner_impl_problem_multiline_password
    FormDesignProblem.OPTION_LABEL_EMPTY -> R.string.os_feature_formdesigner_impl_problem_option_empty
    FormDesignProblem.OPTION_DUPLICATE -> R.string.os_feature_formdesigner_impl_problem_option_duplicate
    FormDesignProblem.RADIO_NEEDS_TWO -> R.string.os_feature_formdesigner_impl_problem_radio_two
    FormDesignProblem.ON_STATE_INVALID -> R.string.os_feature_formdesigner_impl_problem_on_state
}

internal fun warningRes(warning: FormDesignWarning): Int = when (warning) {
    FormDesignWarning.SCRIPT_NOT_RUN -> R.string.os_feature_formdesigner_impl_warning_script
}
