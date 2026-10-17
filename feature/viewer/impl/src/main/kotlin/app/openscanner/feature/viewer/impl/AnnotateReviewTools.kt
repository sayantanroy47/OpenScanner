// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The document tools of the comments panel (FR-ANN-012, FR-ANN-013): link the web addresses on the page, export and import the XFDF
 * and FDF exchange files, and remove or flatten every annotation. Removing and flattening ask first; flattening cannot be undone.
 */
@Composable
internal fun AnnotateReviewTools(
    page: Int,
    onAction: (PdfViewerAction) -> Unit,
    onExport: (Boolean) -> Unit,
    onImport: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirming by remember { mutableStateOf<ReviewConfirm?>(null) }
    Column(modifier = modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_tools_heading),
            style = AppType.sectionHeader,
            color = OsTheme.colors.inkFaint,
        )
        OsSecondaryButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_link_page),
            onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.AutoLink(page))) },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExchangeChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_exchange_export_xfdf),
                onClick = { onExport(true) },
            )
            ExchangeChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_exchange_export_fdf),
                onClick = { onExport(false) },
            )
            ExchangeChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_exchange_import_xfdf),
                onClick = { onImport(true) },
            )
            ExchangeChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_exchange_import_fdf),
                onClick = { onImport(false) },
            )
        }
        val pending = confirming
        if (pending == null) {
            OsSecondaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_remove_all),
                onClick = { confirming = ReviewConfirm.REMOVE_ALL },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            OsSecondaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_flatten),
                onClick = { confirming = ReviewConfirm.FLATTEN },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        } else {
            ConfirmRow(
                confirm = pending,
                onConfirm = {
                    val action: AnnotateAction = when (pending) {
                        ReviewConfirm.REMOVE_ALL -> AnnotateAction.RemoveAll
                        ReviewConfirm.FLATTEN -> AnnotateAction.FlattenAll
                    }
                    onAction(PdfViewerAction.Annotate(action))
                    confirming = null
                },
                onCancel = { confirming = null },
            )
        }
    }
}

@Composable
private fun ExchangeChip(text: String, onClick: () -> Unit) {
    OsChip(
        text = text,
        onClick = onClick,
        modifier = Modifier.heightIn(min = TOUCH_HEIGHT).padding(end = 6.dp),
    )
}

/** The question asked before a change that takes every annotation away. */
@Composable
private fun ConfirmRow(confirm: ReviewConfirm, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val message = stringResource(
        when (confirm) {
            ReviewConfirm.REMOVE_ALL -> ViewerR.string.os_feature_viewer_impl_annotate_remove_all_confirm
            ReviewConfirm.FLATTEN -> ViewerR.string.os_feature_viewer_impl_annotate_flatten_confirm
        },
    )
    val action = stringResource(
        when (confirm) {
            ReviewConfirm.REMOVE_ALL -> ViewerR.string.os_feature_viewer_impl_annotate_remove_all_yes
            ReviewConfirm.FLATTEN -> ViewerR.string.os_feature_viewer_impl_annotate_flatten_yes
        },
    )
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_cancel),
                onClick = onCancel,
            )
            Spacer(modifier = Modifier.width(8.dp))
            OsPrimaryButton(text = action, onClick = onConfirm)
        }
    }
}

/** The two changes that ask first. */
private enum class ReviewConfirm { REMOVE_ALL, FLATTEN }

private val TOUCH_HEIGHT = 48.dp
