// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.ExpirySuggester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpiryState
import app.openscanner.core.model.PersonDocument
import app.openscanner.core.model.PersonId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import kotlin.time.Instant

/**
 * One person, pet, vehicle or home (M2 6.6, FR-LIB-015): its documents, the date each one expires, and the documents still to assign.
 *
 * The one reminder the page can show is the most urgent expiry on it, in words at the top. Nothing is scheduled; the page is the only place
 * a reminder appears, and it appears because the person opened it.
 */
@Composable
fun PersonScreen(
    personId: PersonId,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<PersonViewModel>(
        key = "person-${personId.value}",
        extras = personId.asPersonExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(state.deleted) {
        if (state.deleted) onBack()
    }
    PersonContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

/** The entity page's body, given its state as a value, so the screenshot tests draw it without a ViewModel. */
@Composable
internal fun PersonContent(
    state: PersonUiState,
    onAction: (PersonAction) -> Unit,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expiryFor by remember { mutableStateOf<PersonDocument?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val person = state.person
    OsScreen(
        title = person?.name ?: stringResource(R.string.os_feature_shelves_impl_person_title),
        modifier = modifier,
        trailing = {
            Row {
                OsIconButton(
                    icon = OsIcons.Pin,
                    contentDescription = stringResource(
                        if (state.pinned) R.string.os_feature_shelves_impl_unpin_home else R.string.os_feature_shelves_impl_pin_home,
                    ),
                    onClick = { onAction(PersonAction.TogglePinned) },
                    selected = state.pinned,
                )
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_person_delete),
                    onClick = { confirmDelete = true },
                )
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_back),
                    onClick = onBack,
                )
            }
        },
    ) { contentModifier ->
        LazyColumn(contentModifier) {
            item {
                ReminderLine(state.reminder)
            }
            if (state.loaded && person == null) {
                item {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_shelves_impl_person_gone_title),
                        message = stringResource(R.string.os_feature_shelves_impl_person_gone_message),
                        icon = OsIcons.Page,
                    )
                }
            }
            item {
                OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_person_documents))
            }
            if (state.loaded && state.documents.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_person_no_documents),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.inkMuted,
                        modifier = Modifier.padding(horizontal = 22.dp),
                    )
                }
            }
            items(state.documents, key = { it.document.id.value }) { assigned ->
                AssignedRow(
                    assigned = assigned,
                    now = state.now,
                    suggestion = state.suggestions[assigned.document.id],
                    onOpen = { onOpenDocument(assigned.document.id) },
                    onExpiry = { expiryFor = assigned },
                    onRemove = { onAction(PersonAction.Unassign(assigned.document.id)) },
                    onAcceptSuggestion = { onAction(PersonAction.AcceptSuggestion(assigned.document.id)) },
                )
            }
            item {
                OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_person_add_documents))
            }
            items(state.assignable, key = { it.id.value }) { document ->
                OsListRow(
                    title = document.title,
                    subtitle = stringResource(R.string.os_feature_shelves_impl_person_add_row),
                    leading = OsIcons.Add,
                    onClick = { onAction(PersonAction.Assign(listOf(document.id))) },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    expiryFor?.let { assigned ->
        ExpiryDialog(
            current = assigned.expiresAt,
            onPick = { instant ->
                onAction(PersonAction.SetExpiry(assigned.document.id, instant))
                expiryFor = null
            },
            onDismiss = { expiryFor = null },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.os_feature_shelves_impl_person_delete_title)) },
            text = { Text(stringResource(R.string.os_feature_shelves_impl_person_delete_message)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_person_delete_confirm),
                    onClick = {
                        confirmDelete = false
                        onAction(PersonAction.Delete)
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_cancel),
                    onClick = { confirmDelete = false },
                )
            },
        )
    }
}

@Composable
private fun ReminderLine(reminder: ExpiryState) {
    val text = when (reminder) {
        ExpiryState.EXPIRED -> stringResource(R.string.os_feature_shelves_impl_reminder_expired)
        ExpiryState.SOON -> stringResource(R.string.os_feature_shelves_impl_reminder_soon)
        ExpiryState.OK, ExpiryState.NONE -> null
    } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.warning,
        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
    )
}

@Composable
private fun AssignedRow(
    assigned: PersonDocument,
    now: Instant,
    suggestion: ExpirySuggester.Suggestion?,
    onOpen: () -> Unit,
    onExpiry: () -> Unit,
    onRemove: () -> Unit,
    onAcceptSuggestion: () -> Unit,
) {
    val state = ExpiryState.of(assigned.expiresAt, now)
    val line = expiryText(state, assigned.expiresAt)
    // A suggestion is offered only for a row with no date; a dated row shows its date, and the suggestion is not shown beside it.
    val offered = suggestion?.takeIf { assigned.expiresAt == null }
    val subtitle = when {
        offered != null -> stringResource(R.string.os_feature_shelves_impl_expiry_suggested, formatLocalDay(offered.date))
        line == null -> stringResource(R.string.os_feature_shelves_impl_expiry_none)
        else -> when (line.kind) {
            ExpiryLine.Kind.OK -> stringResource(R.string.os_feature_shelves_impl_expiry_ok, line.day)
            ExpiryLine.Kind.SOON -> stringResource(R.string.os_feature_shelves_impl_expiry_soon, line.day)
            ExpiryLine.Kind.EXPIRED -> stringResource(R.string.os_feature_shelves_impl_expiry_expired, line.day)
        }
    }
    OsListRow(
        title = assigned.document.title,
        subtitle = subtitle,
        leading = OsIcons.Page,
        trailing = {
            Row {
                if (offered != null) {
                    OsIconButton(
                        icon = OsIcons.Check,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_expiry_accept),
                        onClick = onAcceptSuggestion,
                    )
                }
                OsIconButton(
                    icon = OsIcons.Edit,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_expiry_set),
                    onClick = onExpiry,
                )
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_unassign),
                    onClick = onRemove,
                )
            }
        },
        onClick = onOpen,
    )
}

/** The date picker for one assignment's expiry, with a way to clear it. The picked day is taken as the start of that day in UTC. */
@Composable
private fun ExpiryDialog(
    current: Instant?,
    onPick: (Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = current?.toEpochMilliseconds())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            OsTextButton(
                text = stringResource(R.string.os_feature_shelves_impl_expiry_save),
                onClick = {
                    val millis = picker.selectedDateMillis
                    if (millis != null) onPick(Instant.fromEpochMilliseconds(millis))
                },
            )
        },
        dismissButton = {
            OsTextButton(
                text = stringResource(R.string.os_feature_shelves_impl_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        DatePicker(state = picker)
        OsTextButton(
            text = stringResource(R.string.os_feature_shelves_impl_expiry_clear),
            onClick = { onPick(null) },
        )
    }
}

private fun PersonId.asPersonExtras(): CreationExtras =
    MutableCreationExtras().apply { set(PersonViewModel.PERSON_ID, this@asPersonExtras) }
