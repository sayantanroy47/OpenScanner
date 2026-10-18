// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.osAssistedViewModel

/**
 * The start of a batch run (FR-WFL-003, phase 5.5): the recipe, how many documents the batch takes and how many it leaves out, and the
 * password when a step needs one. Start records the run and hands it to the background, then opens the run.
 */
@Composable
fun RecipeRunSetupScreen(
    recipeId: String,
    documentIds: List<String>,
    onBack: () -> Unit,
    onStarted: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<RecipeRunSetupViewModel>(
        extras = extrasOf(recipeId, documentIds),
        key = "recipe-run-$recipeId-${documentIds.joinToString(",")}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecipeRunSetupContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onStarted = onStarted,
        modifier = modifier,
    )
}

private fun extrasOf(recipeId: String, documentIds: List<String>): CreationExtras = MutableCreationExtras().apply {
    set(RecipeRunSetupViewModel.RECIPE_ID, recipeId)
    set(RecipeRunSetupViewModel.DOCUMENT_IDS, documentIds)
}

/** The setup given its state. Stateless, so a screenshot can draw any state. */
@Composable
fun RecipeRunSetupContent(
    state: RecipeRunSetupUiState,
    onAction: (RecipeRunSetupAction) -> Unit,
    onBack: () -> Unit,
    onStarted: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(state.startedRunId) {
        state.startedRunId?.let {
            onAction(RecipeRunSetupAction.StartConsumed)
            onStarted(it)
        }
    }

    Column(modifier.fillMaxSize()) {
        RecipeHeader(
            title = stringResource(R.string.os_feature_recipes_impl_setup_title),
            onBack = onBack,
            subtitle = if (state.recipeName.isBlank()) null else state.recipeName,
        )
        if (state.missing) {
            Text(
                text = stringResource(R.string.os_feature_recipes_impl_missing_message),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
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
            if (!state.loading) {
                Text(
                    text = stringResource(R.string.os_feature_recipes_impl_setup_summary, state.stepCount, state.runnable),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (state.skipped > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.os_feature_recipes_impl_setup_skipped, state.skipped, state.skipped),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (state.noDocuments) {
                    Text(
                        text = stringResource(R.string.os_feature_recipes_impl_setup_no_documents),
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                if (state.needsPassword) {
                    Text(
                        text = stringResource(R.string.os_feature_recipes_impl_setup_password_hint),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    OsTextField(
                        value = state.password,
                        onValueChange = { onAction(RecipeRunSetupAction.SetPassword(it)) },
                        label = stringResource(R.string.os_feature_recipes_impl_setup_password),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    if (state.passwordMissing) {
                        Text(
                            text = stringResource(R.string.os_feature_recipes_impl_setup_password_required),
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_recipes_impl_setup_start),
                    onClick = { onAction(RecipeRunSetupAction.Start) },
                    enabled = state.runnable > 0,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
    }
}
