// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.osDatePickerColors
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.ExpirySuggester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpiryState
import app.openscanner.core.model.PersonDocument
import app.openscanner.core.model.PersonId
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbenchListFrame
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
    val undoHost = LocalUndoHost.current
    val inTrash = stringResource(R.string.os_feature_shelves_impl_person_in_trash)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)

    LaunchedEffect(state.deleted) {
        if (!state.deleted) return@LaunchedEffect
        // Deleted to Trash at once (Y1 + Y2): the page closes and the screen behind offers Undo.
        state.trashed?.let { item ->
            undoHost?.showUndo(inTrash, undoLabel) { viewModel.putBack(item) }
        }
        onBack()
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
    var renaming by remember { mutableStateOf(false) }
    // The picker's search, kept across a rotation (A9c-019).
    var pickerQuery by rememberSaveable { mutableStateOf("") }

    val person = state.person
    val assignCandidates = remember(state.assignable, pickerQuery) { pickerDocuments(state.assignable, pickerQuery) }
    OsWorkbenchListFrame(
        title = person?.name ?: stringResource(R.string.os_feature_shelves_impl_person_title),
        onBack = onBack,
        modifier = modifier,
        actions = {
            OsIconButton(
                icon = OsIcons.Edit,
                contentDescription = stringResource(R.string.os_feature_shelves_impl_rename_action),
                onClick = { renaming = true },
            )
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
                onClick = { onAction(PersonAction.Delete) },
            )
        },
    ) { contentModifier ->
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed, onDismiss = { onAction(PersonAction.DismissError) }) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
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
            item {
                PickerSearchField(query = pickerQuery, onQuery = { pickerQuery = it })
            }
            items(assignCandidates, key = { it.id.value }) { document ->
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

    if (renaming) {
        ShelfRenameSheet(
            initial = person?.name.orEmpty(),
            onConfirm = {
                onAction(PersonAction.Rename(it))
                renaming = false
            },
            onDismiss = { renaming = false },
        )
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
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_expiry_set_for, assigned.document.title),
                    onClick = onExpiry,
                )
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_unassign_for, assigned.document.title),
                    onClick = onRemove,
                )
            }
        },
        onClick = onOpen,
    )
}

/** The date picker for one assignment's expiry, with a way to clear it. The picked day is stored as its start in the person's zone. */
@Composable
private fun ExpiryDialog(
    current: Instant?,
    onPick: (Instant?) -> Unit,
    onDismiss: () -> Unit,
) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = current?.let(::expiryPickerMillis))
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            OsTextButton(
                text = stringResource(R.string.os_feature_shelves_impl_expiry_save),
                onClick = {
                    val millis = picker.selectedDateMillis
                    if (millis != null) onPick(pickedExpiry(millis))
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
        DatePicker(state = picker, colors = osDatePickerColors())
        OsTextButton(
            text = stringResource(R.string.os_feature_shelves_impl_expiry_clear),
            onClick = { onPick(null) },
        )
    }
}

private fun PersonId.asPersonExtras(): CreationExtras =
    MutableCreationExtras().apply { set(PersonViewModel.PERSON_ID, this@asPersonExtras) }
