// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The stamp the stamp tool places next (FR-ANN-011): the standard stamps and the starter text stamps as chips, and a field for a custom
 * text stamp. A chip, or text typed into the field, is the stamp the next tap on the page places.
 */
@Composable
internal fun AnnotateStampChooser(
    stamp: StampChoice?,
    onAction: (PdfViewerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var custom by rememberSaveable { mutableStateOf((stamp as? StampChoice.Text)?.template.orEmpty()) }
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_stamp_hint),
            style = AppType.pageCounter,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_stamp_standard_heading),
            style = AppType.sectionHeader,
            color = OsTheme.colors.inkFaint,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            StampCatalogue.standard.forEach { name ->
                val choice = StampChoice.Standard(name)
                StampChip(
                    text = stampLabel(name),
                    selected = stamp == choice,
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ChooseStamp(choice))) },
                )
            }
        }
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_stamp_text_heading),
            style = AppType.sectionHeader,
            color = OsTheme.colors.inkFaint,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            StampCatalogue.starterText.forEach { text ->
                val choice = StampChoice.Text(text)
                StampChip(
                    text = stampLabel(text),
                    selected = stamp == choice,
                    onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ChooseStamp(choice))) },
                )
            }
        }
        OsTextField(
            value = custom,
            onValueChange = { typed ->
                custom = typed
                if (typed.isNotBlank()) {
                    onAction(PdfViewerAction.Annotate(AnnotateAction.ChooseStamp(StampChoice.Text(typed))))
                } else if (stamp is StampChoice.Text && stamp.template !in StampCatalogue.starterText) {
                    // A cleared custom field clears the custom stamp it chose, so nothing stays selected that the field no longer shows (A7c-023).
                    onAction(PdfViewerAction.Annotate(AnnotateAction.ChooseStamp(null)))
                }
            },
            label = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_stamp_custom_label),
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_stamp_custom_hint),
            style = AppType.metadata,
            color = OsTheme.colors.inkFaint,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** A stamp's name as the person reads it: the standard names and the starter texts have words of their own. */
@Composable
private fun stampLabel(name: String): String {
    val resource = stampLabelResource(name) ?: return name
    return stringResource(resource)
}

@Composable
private fun StampChip(text: String, selected: Boolean, onClick: () -> Unit) {
    OsChip(
        text = text,
        selected = selected,
        onClick = onClick,
        modifier = Modifier.heightIn(min = TOUCH_HEIGHT).padding(end = 6.dp),
    )
}

/**
 * The string that names a standard stamp, by its PDF name, or a starter text stamp by its text; null for a name with no words of its
 * own, which is shown as it is written.
 */
internal fun stampLabelResource(name: String): Int? = when (name) {
    "Approved" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_approved
    "NotApproved" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_not_approved
    "Confidential" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_confidential
    "Draft" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_draft
    "Final" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_final
    "Experimental" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_experimental
    "Expired" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_expired
    "Sold" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_sold
    "ForComment" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_for_comment
    "ForPublicRelease" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_for_public_release
    "NotForPublicRelease" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_not_for_public_release
    "Departmental" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_departmental
    "AsIs" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_as_is
    "TopSecret" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_top_secret
    "Paid" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_paid
    "Sign here" -> ViewerR.string.os_feature_viewer_impl_annotate_stamp_sign_here
    else -> null
}

private val TOUCH_HEIGHT = 48.dp
