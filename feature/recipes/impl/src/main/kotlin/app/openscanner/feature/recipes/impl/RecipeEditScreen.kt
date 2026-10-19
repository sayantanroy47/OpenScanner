// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.domain.recipe.PdfRecipeCodec

/**
 * The recipe editor (FR-WFL-003, phase 5.5): the name, then each step with its settings. Steps are added from the steps this build has,
 * moved, removed and set; Save stores the recipe only when the codec accepts it.
 */
@Composable
fun RecipeEditScreen(
    recipeId: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<RecipeEditorViewModel>(
        extras = extrasOf(recipeId),
        key = "recipe-edit-${recipeId.orEmpty()}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecipeEditContent(
        state = state,
        stepTypes = viewModel.stepTypes,
        parametersOf = viewModel::parametersOf,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

private fun extrasOf(recipeId: String?): CreationExtras = MutableCreationExtras().apply {
    set(RecipeEditorViewModel.RECIPE_ID, recipeId.orEmpty())
}

/** The editor given its state. Stateless, so a screenshot can draw any state. */
@Composable
fun RecipeEditContent(
    state: RecipeEditorUiState,
    stepTypes: List<String>,
    parametersOf: (String) -> List<RecipeParameter>,
    onAction: (RecipeEditorAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(state.savedToken) {
        if (state.savedToken != null) onBack()
    }

    Column(modifier.fillMaxSize()) {
        RecipeHeader(
            title = stringResource(
                if (state.isNew) R.string.os_feature_recipes_impl_edit_new else R.string.os_feature_recipes_impl_edit_title,
            ),
            onBack = onBack,
        )
        if (state.missing) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_recipes_impl_missing_title),
                message = stringResource(R.string.os_feature_recipes_impl_missing_message),
                modifier = Modifier.padding(24.dp),
            )
            return@Column
        }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            OsTextField(
                value = state.draft.name,
                onValueChange = { onAction(RecipeEditorAction.SetName(it)) },
                label = stringResource(R.string.os_feature_recipes_impl_name),
                modifier = Modifier.fillMaxWidth(),
            )

            OsSectionHeader(text = stringResource(R.string.os_feature_recipes_impl_steps))
            if (state.draft.steps.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_recipes_impl_no_steps_yet),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            state.draft.steps.forEachIndexed { index, step ->
                StepCard(
                    number = index + 1,
                    step = step,
                    parameters = parametersOf(step.type),
                    first = index == 0,
                    last = index == state.draft.steps.lastIndex,
                    onAction = onAction,
                )
            }

            OsSectionHeader(text = stringResource(R.string.os_feature_recipes_impl_add_step))
            if (state.draft.steps.size >= PdfRecipeCodec.MAX_STEPS) {
                Text(
                    text = stringResource(R.string.os_feature_recipes_impl_step_limit, PdfRecipeCodec.MAX_STEPS),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stepTypes.forEach { type ->
                        OsChip(
                            text = stepName(type),
                            onClick = { onAction(RecipeEditorAction.AddStep(type)) },
                            leading = OsIcons.Add,
                        )
                    }
                }
            }

            ProblemList(problems = state.problems)

            OsPrimaryButton(
                text = stringResource(R.string.os_feature_recipes_impl_save),
                onClick = { onAction(RecipeEditorAction.Save) },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

/** One step with its position, its move and remove buttons, and one field for each of its settings. */
@Composable
private fun StepCard(
    number: Int,
    step: DraftStep,
    parameters: List<RecipeParameter>,
    first: Boolean,
    last: Boolean,
    onAction: (RecipeEditorAction) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.os_feature_recipes_impl_step_number, number, stepName(step.type)),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            OsIconButton(
                icon = OsIcons.ChevronUp,
                contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_move_up, number),
                onClick = { onAction(RecipeEditorAction.MoveStep(step.key, up = true)) },
                enabled = !first,
            )
            OsIconButton(
                icon = OsIcons.ChevronDown,
                contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_move_down, number),
                onClick = { onAction(RecipeEditorAction.MoveStep(step.key, up = false)) },
                enabled = !last,
            )
            OsIconButton(
                icon = OsIcons.Delete,
                contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_remove_step, number),
                onClick = { onAction(RecipeEditorAction.RemoveStep(step.key)) },
            )
        }
        parameters.forEach { parameter ->
            val value = step.values[parameter.key].orEmpty()
            val label = settingName(parameter.key)
            when (parameter.kind) {
                RecipeParameterKind.FLAG -> OsSwitchRow(
                    title = label,
                    checked = value == RecipeDrafts.TRUE,
                    onCheckedChange = { onAction(RecipeEditorAction.SetValue(step.key, parameter.key, it.toString())) },
                )
                RecipeParameterKind.CHOICE -> {
                    Text(
                        text = label,
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        parameter.options.forEach { option ->
                            OsChip(
                                text = choiceName(option),
                                selected = option == value,
                                onClick = { onAction(RecipeEditorAction.SetValue(step.key, parameter.key, option)) },
                            )
                        }
                    }
                }
                RecipeParameterKind.NUMBER -> OsTextField(
                    value = value,
                    onValueChange = { onAction(RecipeEditorAction.SetValue(step.key, parameter.key, it)) },
                    label = label,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                RecipeParameterKind.TEXT -> OsTextField(
                    value = value,
                    onValueChange = { onAction(RecipeEditorAction.SetValue(step.key, parameter.key, it)) },
                    label = label,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
    }
}
