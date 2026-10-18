// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/** Splits one PDF document into new documents (FR-PDF-003): by page ranges, every N pages, by target size, or by bookmarks. */
@Composable
fun SplitScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<SplitViewModel>(
        key = "pdf-split-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_split_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(SplitAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY, OrganizeStatus.SAVING -> {
                    if (state.resultDocumentIds.isNotEmpty()) {
                        PdfIntro(
                            pluralStringResource(
                                R.plurals.os_feature_pagetools_impl_split_done,
                                state.resultDocumentIds.size,
                                state.resultDocumentIds.size,
                            ),
                        )
                        if (state.oversizedPages.isNotEmpty()) {
                            val oversized = state.oversizedPages.size
                            PdfIntro(pluralStringResource(R.plurals.os_feature_pagetools_impl_split_oversized, oversized, oversized))
                        }
                        OsPrimaryButton(
                            text = stringResource(R.string.os_feature_pagetools_impl_done),
                            onClick = onDone,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                        )
                    } else {
                        SplitForm(state = state, onAction = viewModel::onAction)
                    }
                }
            }
            state.errorKey?.let { PdfErrorLine(it) }
        }
    }
}

@Composable
private fun SplitForm(state: SplitUiState, onAction: (SplitAction) -> Unit) {
    PdfIntro(pluralStringResource(R.plurals.os_feature_pagetools_impl_split_intro, state.pageCount, state.pageCount))
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(SplitChoice.entries, key = { it.name }) { choice ->
            OsChip(
                text = stringResource(choice.labelRes()),
                onClick = { onAction(SplitAction.Choose(choice)) },
                selected = state.choice == choice,
            )
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        when (state.choice) {
            SplitChoice.RANGES -> PdfTextField(
                value = state.rangesText,
                onValueChange = { onAction(SplitAction.SetRanges(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_split_ranges_label),
            )

            SplitChoice.EVERY -> PdfTextField(
                value = state.everyText,
                onValueChange = { onAction(SplitAction.SetEvery(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_split_every_label),
            )

            SplitChoice.SIZE -> PdfTextField(
                value = state.targetMbText,
                onValueChange = { onAction(SplitAction.SetTargetMb(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_split_size_label),
            )

            SplitChoice.BOOKMARKS -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_split_bookmarks_hint))
        }
        state.previewParts?.let { parts ->
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_split_parts, parts),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_split_run),
        onClick = { onAction(SplitAction.Split) },
        enabled = !state.busy,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
    )
}

/** The label of each split choice, as a string resource. */
private fun SplitChoice.labelRes(): Int = when (this) {
    SplitChoice.RANGES -> R.string.os_feature_pagetools_impl_split_mode_ranges
    SplitChoice.EVERY -> R.string.os_feature_pagetools_impl_split_mode_every
    SplitChoice.BOOKMARKS -> R.string.os_feature_pagetools_impl_split_mode_bookmarks
    SplitChoice.SIZE -> R.string.os_feature_pagetools_impl_split_mode_size
}
