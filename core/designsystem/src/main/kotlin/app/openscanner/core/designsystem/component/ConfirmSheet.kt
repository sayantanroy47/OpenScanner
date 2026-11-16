// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.openscanner.core.designsystem.R
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The one confirm the app asks (the redesign's Y1 rule, with Y2's Trash): **only something that cannot come back
 * asks first**, and when it asks, it says what it is about to lose.
 *
 * A bottom sheet (never a centred dialog), in this order:
 *
 * 1. a [title] that **names the thing**: "Delete Tenancy letter forever?", not "Delete forever?";
 * 2. one line of [consequence], in the person's terms: "Its 2 pages and their text leave this phone now. This can't
 *    be undone.";
 * 3. optional [extra] content, such as the thumbnails of the pages that would go;
 * 4. the danger button ([confirmLabel], for example "Delete forever"), full width;
 * 5. the **safe button** ([keepLabel], "Keep it" by default), full width and last. It is also what Back, a drag down
 *    and a scrim tap mean, and it takes the keyboard's first focus, so Enter on a hardware keyboard never deletes.
 *
 * Everything removable goes to Trash with Undo instead (R.2); this sheet is for "Empty Trash", "Delete forever", the
 * privacy activity log, crash reports and the few replacements with no way back. See [ConfirmDeleteForeverSheet]
 * for the most common one.
 *
 * @param onConfirm the danger action. The sheet does not close itself: the caller removes it, usually in the same
 *   state change that starts the delete.
 * @param onDismiss the safe answer, from the safe button, Back, a drag or a scrim tap.
 * @param danger false for a confirm that loses nothing for good (restore a backup over the library): the confirm
 *   button is then the screen's primary button rather than the danger wash.
 */
@Composable
fun ConfirmSheet(
    title: String,
    consequence: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    keepLabel: String = stringResource(R.string.os_core_designsystem_confirm_keep),
    danger: Boolean = true,
    extra: (@Composable () -> Unit)? = null,
) {
    val safeFocus = remember { FocusRequester() }
    OsBottomSheet(onDismiss = onDismiss, modifier = modifier) {
        OsSheetTitle(title = title)
        if (consequence.isNotBlank()) {
            Text(
                text = consequence,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (extra != null) extra()
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = OsSpacing.xxs),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            if (danger) {
                OsDangerButton(text = confirmLabel, onClick = onConfirm, modifier = Modifier.fillMaxWidth())
            } else {
                OsPrimaryButton(text = confirmLabel, onClick = onConfirm, modifier = Modifier.fillMaxWidth())
            }
            OsSecondaryButton(
                text = keepLabel,
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(safeFocus),
            )
        }
        // The safe answer is the default: it holds focus first, so a hardware keyboard's Enter keeps the thing. Asked
        // from inside the sheet's own window; if the button is not attached yet, the request is simply skipped.
        LaunchedEffect(safeFocus) { runCatching { safeFocus.requestFocus() } }
    }
}

/**
 * "Delete forever" for one thing in Trash, with the words already chosen: "Delete [name] forever?", the consequence
 * (its pages and their text, when [pageCount] is known, otherwise [consequence]) and "Keep in Trash" as the safe
 * answer.
 *
 * @param name the thing's own name as the person knows it ("Tenancy letter"), never an id.
 * @param pageCount the pages that leave with it, or null for a thing without pages; then [consequence] is required.
 * @param consequence the line to show when [pageCount] is null, for example "The rule and its log leave this phone
 *   now. This can't be undone."
 */
@Composable
fun ConfirmDeleteForeverSheet(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    pageCount: Int? = null,
    consequence: String? = null,
) {
    val line = when {
        pageCount != null -> pluralStringResource(
            R.plurals.os_core_designsystem_confirm_consequence_pages,
            pageCount,
            pageCount,
        )

        consequence != null -> consequence

        else -> ""
    }
    ConfirmSheet(
        title = stringResource(R.string.os_core_designsystem_confirm_delete_forever_title, name),
        consequence = line,
        confirmLabel = stringResource(R.string.os_core_designsystem_confirm_delete_forever_action),
        keepLabel = stringResource(R.string.os_core_designsystem_confirm_keep_in_trash),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}
