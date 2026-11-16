// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.UnsureWordStyle
import app.openscanner.core.domain.convert.ScanReading
import app.openscanner.core.domain.convert.ScannedPage

/**
 * The check of a scanned PDF's recognised text before its document is written (G-005). Each page is shown with its text in a field the
 * person can correct, and the words the recogniser was least sure of are underlined. "Write" makes the document from the text as it now
 * reads; "Cancel" stops the save. A tick box stops the check from being offered again; the tool's Advanced switch turns it back on.
 */
@Composable
internal fun RecognisedTextReview(
    reading: ScanReading,
    onEdit: (pageIndex: Int, text: String) -> Unit,
    onWrite: (skipChecks: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var skipChecks by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = OsTheme.colors.background) {
            // Clear of the status and navigation bars and of the keyboard, so the buttons and the field being typed in stay in reach.
            Column(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(OsSpacing.md)) {
                Text(
                    text = stringResource(R.string.os_feature_convert_impl_review_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = OsTheme.colors.ink,
                )
                Text(
                    text = stringResource(R.string.os_feature_convert_impl_review_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = OsSpacing.xxs),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = OsSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
                ) {
                    items(reading.pages, key = { it.index }) { page ->
                        ReviewPage(page, onEdit)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs, Alignment.End),
                ) {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_convert_impl_review_cancel),
                        onClick = onCancel,
                    )
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_convert_impl_review_write),
                        onClick = { onWrite(skipChecks) },
                    )
                }
                // The whole row is the tick box's target, label included, and reads as one checkbox to TalkBack.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = OsSpacing.xxs)
                        .toggleable(value = skipChecks, role = Role.Checkbox, onValueChange = { skipChecks = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = skipChecks, onCheckedChange = null)
                    Text(
                        text = stringResource(R.string.os_feature_convert_impl_review_skip),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.ink,
                    )
                }
            }
        }
    }
}

/** One page of the check: its heading, how many words are unsure, and its text in a field that can be corrected. */
@Composable
private fun ReviewPage(page: ScannedPage, onEdit: (pageIndex: Int, text: String) -> Unit) {
    // The field keeps what the person has typed, and is keyed by the page alone so a change of text does not move the cursor.
    var value by remember(page.index) { mutableStateOf(page.text) }
    val unsure = page.unsure
    Column(verticalArrangement = Arrangement.spacedBy(OsSpacing.xxs)) {
        Text(
            text = stringResource(R.string.os_feature_convert_impl_review_page, page.index + 1),
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        if (unsure.isNotEmpty()) {
            Text(
                text = pluralStringResource(R.plurals.os_feature_convert_impl_review_unsure, unsure.size, unsure.size),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
        OutlinedTextField(
            value = value,
            onValueChange = {
                value = it
                onEdit(page.index, it)
            },
            // Underlines the words the recogniser was least sure of, while the text is still as it was read.
            visualTransformation = if (unsure.isEmpty() || value != page.text) {
                VisualTransformation.None
            } else {
                UnsureWords(unsure)
            },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Underlines the character ranges of [unsure] without changing the text, so the offsets stay the same. */
private class UnsureWords(private val unsure: List<IntRange>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val marked = AnnotatedString.Builder(text)
        for (range in unsure) {
            val end = (range.last + 1).coerceAtMost(text.length)
            if (range.first < end) {
                marked.addStyle(UnsureWordStyle, range.first, end)
            }
        }
        return TransformedText(marked.toAnnotatedString(), OffsetMapping.Identity)
    }
}
