// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.search.TimelineMonth
import app.openscanner.core.model.Document
import app.openscanner.core.ui.PageThumbnail

/**
 * The timeline (FR-LIB-011): the library's documents under the month each was scanned, newest month first, with the count
 * beside the month's name. A document is one row, as it is in the search results, so the screen reads the same way.
 *
 * Tapping a row opens the document. The timeline has no editing of its own: it is a way of finding a scan by when it was made.
 */
@Composable
fun TimelineScreen(
    viewModel: TimelineViewModel,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onOpenDocument: (documentId: String) -> Unit = {},
    /** Reads the library again after a read that failed (R09c-011). */
    onRetry: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 18.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_search_impl_cd_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.os_feature_search_impl_timeline_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }

        if (state.failed && state.months.isEmpty()) {
            // The library could not be read and there is no list to keep: say so, and offer to read it again.
            OsEmptyState(
                title = stringResource(R.string.os_feature_search_impl_timeline_error_title),
                message = stringResource(R.string.os_feature_search_impl_timeline_error_message),
                action = {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_search_impl_timeline_retry),
                        onClick = onRetry,
                    )
                },
            )
        } else if (state.loaded && state.months.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_search_impl_timeline_empty),
                scene = EmptyScene.LIBRARY,
                message = stringResource(R.string.os_feature_search_impl_timeline_empty_subtitle),
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 32.dp),
            ) {
                state.months.forEach { month ->
                    item(key = "month-" + month.month.toString()) { MonthHeader(month) }
                    items(month.documents, key = { "doc-" + it.id.value }) { document ->
                        TimelineRow(document = document, onClick = { onOpenDocument(document.id.value) })
                    }
                }
            }
        }
    }
}

/** The month's name and how many documents it holds, in the board's section style. */
@Composable
private fun MonthHeader(month: TimelineMonth) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val firstDay = month.month.atDay(1)
    val name = if (month.month.year == java.time.LocalDate.now().year) {
        OsDates.month(firstDay, locale)
    } else {
        OsDates.monthYear(firstDay, locale)
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A heading, so a screen reader can jump from month to month (A9d).
        Text(
            text = name,
            color = OsTheme.colors.ink,
            style = AppType.sectionHeader,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = pluralStringResource(R.plurals.os_feature_search_impl_timeline_count, month.count, month.count),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall.tabular(),
        )
    }
}

/** One document: its cover, its title, and how many pages it has. */
@Composable
private fun TimelineRow(document: Document, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PaperStack(pageCount = document.pageCount.coerceAtLeast(1), modifier = Modifier.size(width = 44.dp, height = 58.dp)) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                alignment = Alignment.TopCenter,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(
                    R.plurals.os_feature_search_impl_timeline_pages,
                    document.pageCount,
                    document.pageCount,
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
