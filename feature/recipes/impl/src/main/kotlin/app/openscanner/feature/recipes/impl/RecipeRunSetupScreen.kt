// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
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
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.osAssistedViewModel

/**
 * "Run on…" (R.7; FR-WFL-003): the automation, how many documents it takes and how many it leaves out, the recent documents to choose
 * from when none were chosen, and the password when a step needs one. A copy run is recorded and handed to the background, then
 * opened; an in-place run acts at once and opens the log.
 */
@Composable
fun RecipeRunSetupScreen(
    recipeId: String,
    documentIds: List<String>,
    onBack: () -> Unit,
    onStarted: (String) -> Unit,
    onRanInPlace: () -> Unit,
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
        onRanInPlace = onRanInPlace,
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
    onRanInPlace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(state.startedRunId, state.ranInPlace) {
        state.startedRunId?.let {
            onAction(RecipeRunSetupAction.StartConsumed)
            onStarted(it)
        }
        if (state.ranInPlace != null) {
            onAction(RecipeRunSetupAction.StartConsumed)
            onRanInPlace()
        }
    }

    // Edge to edge: Start stops above the system's navigation bar, and above the keyboard while the password is typed (N1).
    Column(modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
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
            if (state.loading) {
                repeat(LOADING_ROWS) { OsSkeletonRow(leading = false) }
                return@Column
            }
            Text(
                text = pluralStringResource(R.plurals.os_feature_recipes_impl_setup_summary, state.runnable, state.runnable),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(
                    if (state.makesCopies) {
                        R.string.os_feature_recipes_impl_setup_copies
                    } else {
                        R.string.os_feature_recipes_impl_setup_in_place
                    },
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (state.skipped > 0) {
                Text(
                    text = pluralStringResource(
                        if (state.makesCopies) {
                            R.plurals.os_feature_recipes_impl_setup_skipped
                        } else {
                            R.plurals.os_feature_recipes_impl_setup_gone
                        },
                        state.skipped,
                        state.skipped,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (state.choosing) {
                Text(
                    text = stringResource(R.string.os_feature_recipes_impl_setup_choose),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
                if (state.recent.isEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_recipes_impl_setup_no_recent),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                state.recent.forEach { document ->
                    val usable = document.copyable || !state.makesCopies
                    OsListRow(
                        title = document.title,
                        subtitle = if (usable) null else stringResource(R.string.os_feature_recipes_impl_setup_not_pdf),
                        onClick = if (usable) ({ onAction(RecipeRunSetupAction.Toggle(document.id)) }) else null,
                        trailing = {
                            Checkbox(
                                checked = document.id in state.picked,
                                onCheckedChange = if (usable) ({ onAction(RecipeRunSetupAction.Toggle(document.id)) }) else null,
                                enabled = usable,
                            )
                        },
                    )
                }
            }
            if (state.noDocuments) {
                Text(
                    text = stringResource(
                        if (state.makesCopies) {
                            R.string.os_feature_recipes_impl_setup_no_documents
                        } else {
                            R.string.os_feature_recipes_impl_setup_no_any
                        },
                    ),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (state.startFailed) {
                Text(
                    text = stringResource(R.string.os_feature_recipes_impl_setup_start_failed),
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
                    secret = true,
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
                text = pluralStringResource(R.plurals.os_feature_recipes_impl_setup_start, state.runnable, state.runnable),
                onClick = { onAction(RecipeRunSetupAction.Start) },
                // Disabled while a start is in flight, so a second tap does not start a second run of the same copies.
                enabled = state.runnable > 0 && !state.starting,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

private const val LOADING_ROWS = 3
