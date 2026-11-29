// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeItem
import app.openscanner.core.domain.recipe.RecipeItemState
import app.openscanner.core.domain.recipe.RecipeRunView
import app.openscanner.core.ui.osAssistedViewModel

/**
 * One batch run (FR-WFL-003, phase 5.5): the progress bar, the result summary, and each document's record. It follows the run while the
 * background worker runs it, and shows the result once the run has finished.
 */
@Composable
fun RecipeRunScreen(
    runId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<RecipeRunViewModel>(
        extras = extrasOf(runId),
        key = "recipe-run-$runId",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecipeRunContent(state = state, onBack = onBack, modifier = modifier)
}

private fun extrasOf(runId: String): CreationExtras = MutableCreationExtras().apply {
    set(RecipeRunViewModel.RUN_ID, runId)
}

/** The run screen given its state. Stateless, so a screenshot can draw any state. */
@Composable
fun RecipeRunContent(
    state: RecipeRunUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val run = state.run
    // Edge to edge: the last record stops above the system's navigation bar (N1), not under its buttons.
    Column(modifier.fillMaxSize().navigationBarsPadding()) {
        RecipeHeader(
            title = stringResource(R.string.os_feature_recipes_impl_run_title),
            onBack = onBack,
            subtitle = run?.recipeName?.takeIf { it.isNotBlank() },
        )
        if (!state.loading && run == null) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_recipes_impl_run_missing_title),
                message = stringResource(R.string.os_feature_recipes_impl_run_missing_message),
                modifier = Modifier.padding(24.dp),
            )
            return@Column
        }
        if (run != null) {
            // Lazy: a batch of hundreds of documents composes only the rows on screen, and each progress update does not recompose them all.
            LazyColumn(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                item(key = "summary") { ProgressSummary(run = run) }
                items(run.items, key = { it.documentId }) { item -> ItemRow(item = item) }
            }
        }
    }
}

/** How far the batch has got, and the result once it has finished. */
@Composable
private fun ProgressSummary(run: RecipeRunView) {
    val total = run.items.size
    val succeeded = run.items.count { it.state == RecipeItemState.DONE }
    val fraction = if (total == 0) 0f else run.handled.toFloat() / total
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .background(OsTheme.colors.surfaceRaised)
                // The bar is a progress indicator to a screen reader too; the line under it says the same in words.
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(8.dp)
                    .background(OsTheme.colors.accentFill),
            )
        }
        Text(
            text = if (run.finished) {
                stringResource(R.string.os_feature_recipes_impl_run_result, succeeded, run.failed)
            } else {
                pluralStringResource(R.plurals.os_feature_recipes_impl_run_progress, total, run.handled, total)
            },
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** One document's record: its state and, when it failed, the step and the reason. */
@Composable
private fun ItemRow(item: RecipeItem) {
    val subtitle = when (item.state) {
        RecipeItemState.QUEUED -> stringResource(R.string.os_feature_recipes_impl_item_waiting)
        RecipeItemState.RUNNING -> stringResource(R.string.os_feature_recipes_impl_item_working)
        RecipeItemState.DONE -> stringResource(R.string.os_feature_recipes_impl_item_done)
        RecipeItemState.FAILED -> stringResource(reasonRes(item.reasonKey))
    }
    OsListRow(
        title = item.title.ifBlank { item.documentId },
        subtitle = subtitle,
        leading = when (item.state) {
            RecipeItemState.DONE -> OsIcons.Check
            RecipeItemState.FAILED -> OsIcons.Warning
            else -> OsIcons.Pages
        },
    )
}
