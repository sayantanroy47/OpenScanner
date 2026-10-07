// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/**
 * Searching the library (FR-SRCH-001).
 *
 * The field takes focus on entry, because a user who tapped Search has already decided to type - making
 * them tap a second time is the kind of small friction that makes a feature feel unfinished. Everything
 * else is the list: each result carries the document's title, the matched text with the match bracketed,
 * and a badge saying which of the two passes found it.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusRequester = androidx.compose.runtime.remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        // Focus on entry, once: re-requesting it on every recomposition would fight the user for the
        // caret while they scroll the results.
        focusRequester.requestFocus()
    }

    OsScreen(
        title = stringResource(R.string.os_feature_search_impl_title),
        modifier = modifier,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { viewModel.onAction(SearchAction.SetQuery(it)) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.os_feature_search_impl_placeholder)) },
                leadingIcon = { androidx.compose.material3.Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        OsIconButton(
                            icon = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.os_feature_search_impl_cd_clear),
                            onClick = { viewModel.onAction(SearchAction.Clear) },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        // Dismissing the keyboard is what lets the user read the results on a phone whose
                        // keyboard covers two thirds of the screen.
                        keyboard?.hide()
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .focusRequester(focusRequester),
            )

            when {
                state.searching && state.results.isEmpty() -> {
                    SearchProgress()
                }

                state.isEmptyResult -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_no_results),
                        message = stringResource(
                            R.string.os_feature_search_impl_no_results_subtitle,
                            state.query.trim(),
                        ),
                    )
                }

                state.isIndexEmpty -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_empty_index),
                        message = stringResource(R.string.os_feature_search_impl_empty_index_subtitle),
                    )
                }

                state.results.isEmpty() -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_search_impl_prompt),
                        message = stringResource(R.string.os_feature_search_impl_prompt_subtitle),
                    )
                }

                else -> {
                    ResultList(
                        state = state,
                        onOpen = { viewModel.onAction(SearchAction.Open(it)) },
                        onDelete = { viewModel.onAction(SearchAction.Delete(it)) },
                    )
                }
            }
        }
    }
}

/** The results, newest-rank-first within each badge group. */
@Composable
private fun ResultList(
    state: SearchUiState,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Text(
            text = pluralStringResource(
                R.plurals.os_feature_search_impl_result_count,
                state.results.size,
                state.results.size,
            ),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(state.results, key = { it.pageId + it.documentId }) { hit ->
                ResultRow(
                    hit = hit,
                    onOpen = { onOpen(hit.documentId) },
                    onDelete = { onDelete(hit.documentId) },
                )
            }
        }
    }
}

/** One result: the badge, the title, and the matched text with its match bracketed. */
@Composable
private fun ResultRow(
    hit: SearchHit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(
                    when {
                        hit.matchedInTitle -> {
                            R.string.os_feature_search_impl_badge_title
                        }

                        hit.source == app.openscanner.core.domain.search.SearchSource.SUBSTRING -> {
                            R.string.os_feature_search_impl_badge_contains
                        }

                        else -> {
                            R.string.os_feature_search_impl_badge_text
                        }
                    },
                ),
                onClick = onOpen,
            )
            Spacer(Modifier.weight(1f))
            OsIconButton(
                icon = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.os_feature_search_impl_cd_delete),
                onClick = onDelete,
            )
        }
        OsListRow(
            title = hit.title,
            subtitle = hit.snippet,
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        OsDivider()
    }
}

@Composable
private fun SearchProgress() {
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        CircularProgressIndicator(color = OsTheme.colors.accent)
    }
}

/** A hairline between results; the design system's divider is a colour and a thickness. */
@Composable
private fun OsDivider() {
    androidx.compose.material3.HorizontalDivider(color = OsTheme.colors.outline)
}
