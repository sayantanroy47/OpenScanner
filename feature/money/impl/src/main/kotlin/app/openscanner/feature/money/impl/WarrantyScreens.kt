// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.money.WarrantyStatuses
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import app.openscanner.core.ui.OsWorkbenchListFrame
import kotlinx.coroutines.launch
import java.time.LocalDate

/** The words a warranty problem is shown with. */
internal fun warrantyProblemRes(problem: WarrantyProblem): Int = when (problem) {
    WarrantyProblem.PRODUCT -> R.string.os_feature_money_impl_problem_product
    WarrantyProblem.PURCHASED_ON -> R.string.os_feature_money_impl_problem_purchased_on
    WarrantyProblem.FUTURE_DATE -> R.string.os_feature_money_impl_problem_future_date
    WarrantyProblem.MONTHS -> R.string.os_feature_money_impl_problem_months
    WarrantyProblem.NOT_FOUND -> R.string.os_feature_money_impl_problem_not_found
    WarrantyProblem.STORAGE -> R.string.os_feature_money_impl_problem_storage
    WarrantyProblem.PACK -> R.string.os_feature_money_impl_problem_pack
    WarrantyProblem.RESTORE -> R.string.os_feature_money_impl_problem_restore
    WarrantyProblem.DELETE -> R.string.os_feature_money_impl_problem_delete
}

/**
 * The warranty list (M2 6.2-05, FR-AI-013): every product with the date its cover ends and where it stands. A list screen on the
 * workbench's frame (R.14): the back arrow, the title, and "New warranty" as the + icon.
 */
@Composable
fun WarrantiesScreen(
    viewModel: WarrantiesViewModel,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (WarrantyId) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hostState = remember { SnackbarHostState() }
    val deletedMessage = stringResource(R.string.os_feature_money_impl_deleted)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)
    val restoreFailedMessage = stringResource(R.string.os_feature_money_impl_restore_failed)
    val deleteFailedMessage = stringResource(R.string.os_feature_money_impl_problem_delete)

    LaunchedEffect(state.lastDeleted) {
        if (state.lastDeleted != null) {
            val result = hostState.showSnackbar(message = deletedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete() else viewModel.dismissUndo()
        }
    }

    LaunchedEffect(state.restoreFailed) {
        if (state.restoreFailed) {
            hostState.showSnackbar(message = restoreFailedMessage)
            viewModel.acknowledgeRestoreFailure()
        }
    }

    LaunchedEffect(state.deleteFailed) {
        if (state.deleteFailed) {
            hostState.showSnackbar(message = deleteFailedMessage)
            viewModel.acknowledgeDeleteFailure()
        }
    }

    Box(Modifier.fillMaxSize()) {
        OsWorkbenchListFrame(
            title = stringResource(R.string.os_feature_money_impl_warranties_title),
            onBack = onBack,
            actions = {
                OsIconButton(
                    icon = OsIcons.Add,
                    contentDescription = stringResource(R.string.os_feature_money_impl_warranty_new),
                    onClick = onAdd,
                )
            },
        ) { modifier ->
            LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OsSpacing.xl)) {
                if (state.loaded && state.warranties.isEmpty()) {
                    item {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_money_impl_warranties_empty_title),
                            message = stringResource(R.string.os_feature_money_impl_warranties_empty_message),
                            action = {
                                OsPrimaryButton(
                                    text = stringResource(R.string.os_feature_money_impl_warranty_new),
                                    onClick = onAdd,
                                )
                            },
                        )
                    }
                }
                items(state.warranties, key = { it.id.value }) { warranty ->
                    WarrantyRow(
                        warranty = warranty,
                        today = state.today,
                        onOpen = { onOpen(warranty.id) },
                        onDelete = { viewModel.delete(warranty) },
                    )
                }
            }
        }
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
    }
}

@Composable
private fun WarrantyRow(
    warranty: Warranty,
    today: LocalDate,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val status = statusText(WarrantyStatuses.of(warranty, today))
    OsListRow(
        title = warranty.product,
        subtitle = stringResource(
            R.string.os_feature_money_impl_warranty_expires,
            MoneyFormat.dateText(warranty.expiresOn, locale),
        ) + " · " + status,
        onClick = onOpen,
        modifier = Modifier.padding(horizontal = OsSpacing.md),
        trailing = {
            OsIconButton(
                icon = OsIcons.Delete,
                contentDescription = stringResource(R.string.os_feature_money_impl_delete),
                onClick = onDelete,
            )
        },
    )
}

/**
 * One warranty (M2 6.2-05, FR-AI-013): its product, its purchase and its term, the expiry those give, the two documents linked to it,
 * and the three things done with it on the person's tap: the calendar entry, the claim pack, and the delete.
 */
@Composable
fun WarrantyEditorScreen(
    viewModel: WarrantyEditorViewModel,
    onDone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val labels = reportLabels()
    val hostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deletedMessage = stringResource(R.string.os_feature_money_impl_deleted)
    val undoLabel = stringResource(R.string.os_feature_money_impl_undo)
    val noAppMessage = stringResource(R.string.os_feature_money_impl_no_app)
    val savedMessage = stringResource(R.string.os_feature_money_impl_saved)
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val discardTitle = stringResource(R.string.os_feature_money_impl_discard_title)
    val discardConsequence = stringResource(R.string.os_feature_money_impl_discard_consequence)
    val discardConfirm = stringResource(R.string.os_feature_money_impl_discard_confirm)

    LaunchedEffect(state.deleted) {
        if (state.deleted != null) {
            val result = hostState.showSnackbar(message = deletedMessage, actionLabel = undoLabel)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete() else onDone()
        }
    }
    // The form stays open after a save, so the person sees that it was kept (A12c-215).
    LaunchedEffect(state.saveCount) {
        if (state.saveCount > 0) hostState.showSnackbar(savedMessage)
    }

    Box(Modifier.fillMaxSize()) {
        OsWorkbenchListFrame(
            title = stringResource(
                if (state.isNew) R.string.os_feature_money_impl_warranty_new else R.string.os_feature_money_impl_warranty_edit,
            ),
            // Leaving a form with a change in it asks first, so an edit is not lost by a stray Back (A12c-216).
            onBack = { if (state.changed) confirmDiscard = true else onDone() },
            primaryLabel = stringResource(R.string.os_feature_money_impl_save),
            onPrimary = { viewModel.save() },
            primaryEnabled = !state.saving,
        ) { modifier ->
            val picking = state.picking
            if (picking != null) {
                DocumentPicker(
                    documents = state.documents,
                    onPick = { id: DocumentId -> viewModel.linkDocument(picking, id) },
                    onClose = { viewModel.openPicker(null) },
                    modifier = modifier,
                )
            } else {
                Column(
                    modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WarrantyTextField(
                        state.product,
                        R.string.os_feature_money_impl_warranty_product,
                        error = state.problem == WarrantyProblem.PRODUCT,
                    ) {
                        viewModel.onField(WarrantyField.PRODUCT, it)
                    }
                    WarrantyTextField(state.model, R.string.os_feature_money_impl_warranty_model) {
                        viewModel.onField(WarrantyField.MODEL, it)
                    }
                    WarrantyTextField(state.serial, R.string.os_feature_money_impl_warranty_serial) {
                        viewModel.onField(WarrantyField.SERIAL, it)
                    }
                    WarrantyTextField(
                        state.purchasedOn,
                        R.string.os_feature_money_impl_warranty_purchased,
                        error = state.problem == WarrantyProblem.PURCHASED_ON || state.problem == WarrantyProblem.FUTURE_DATE,
                    ) {
                        viewModel.onField(WarrantyField.PURCHASED_ON, it)
                    }
                    WarrantyTextField(
                        state.months,
                        R.string.os_feature_money_impl_warranty_months,
                        KeyboardType.Number,
                        error = state.problem == WarrantyProblem.MONTHS,
                    ) {
                        viewModel.onField(WarrantyField.MONTHS, it)
                    }

                    val saved = state.saved
                    if (saved != null) {
                        Text(
                            text = stringResource(
                                R.string.os_feature_money_impl_warranty_expires,
                                MoneyFormat.dateText(saved.expiresOn, locale),
                            ) +
                                " · " + statusText(WarrantyStatuses.of(saved, state.today)),
                            style = MaterialTheme.typography.titleSmall,
                            color = OsTheme.colors.ink,
                        )
                    }

                    OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_warranty_link_receipt))
                    DocumentLinkRow(
                        title = state.documents.firstOrNull { it.id == state.receiptDocumentId }?.title,
                        linked = state.receiptDocumentId != null,
                        onChoose = { viewModel.openPicker(DocumentSlot.RECEIPT) },
                        onRemove = { viewModel.unlinkDocument(DocumentSlot.RECEIPT) },
                    )
                    OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_warranty_link_photo))
                    DocumentLinkRow(
                        title = state.documents.firstOrNull { it.id == state.photoDocumentId }?.title,
                        linked = state.photoDocumentId != null,
                        onChoose = { viewModel.openPicker(DocumentSlot.PHOTO) },
                        onRemove = { viewModel.unlinkDocument(DocumentSlot.PHOTO) },
                    )

                    state.problem?.let { problem ->
                        Text(
                            text = stringResource(warrantyProblemRes(problem)),
                            color = OsTheme.colors.accent,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    if (saved != null) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_warranty_remind),
                            onClick = {
                                if (!startIfHandled(context, calendarIntent(saved.product, saved.expiresOn))) {
                                    scope.launch { hostState.showSnackbar(noAppMessage) }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_money_impl_warranty_pack),
                            enabled = !state.packing,
                            onClick = { viewModel.claimPack(labels) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        state.claimPackPath?.let { path ->
                            Text(
                                text = stringResource(R.string.os_feature_money_impl_warranty_pack_ready),
                                style = MaterialTheme.typography.labelLarge,
                                color = OsTheme.colors.ink,
                            )
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_money_impl_export_share),
                                onClick = {
                                    if (!startIfHandled(context, shareIntent(context, path, CLAIM_PACK_MIME))) {
                                        scope.launch { hostState.showSnackbar(noAppMessage) }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        OsTextButton(
                            text = stringResource(R.string.os_feature_money_impl_delete),
                            onClick = { viewModel.delete() },
                        )
                    }
                }
            }
        }
        OsSnackbarHost(hostState, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
        if (confirmDiscard) {
            ConfirmSheet(
                title = discardTitle,
                consequence = discardConsequence,
                confirmLabel = discardConfirm,
                onConfirm = {
                    confirmDiscard = false
                    onDone()
                },
                onDismiss = { confirmDiscard = false },
            )
        }
    }
}

/** One labelled text field of the warranty form. A field the problem names is marked as in error. */
@Composable
private fun WarrantyTextField(
    value: String,
    label: Int,
    keyboard: KeyboardType = KeyboardType.Text,
    error: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        isError = error,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A link to a library document, with the way to choose another one, or remove the link. */
@Composable
private fun DocumentLinkRow(
    title: String?,
    linked: Boolean,
    onChoose: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (linked && title != null) title else stringResource(R.string.os_feature_money_impl_link_none),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OsTextButton(text = stringResource(R.string.os_feature_money_impl_link_choose), onClick = onChoose)
        if (linked) {
            OsTextButton(text = stringResource(R.string.os_feature_money_impl_link_remove), onClick = onRemove)
        }
    }
}

private const val CLAIM_PACK_MIME: String = "application/zip"

/**
 * Opens [intent] when an app on the device handles it, and returns true. Without one there is nothing to open: the screen is not
 * crashed, and false tells the caller to say so.
 */
internal fun startIfHandled(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (expected: ActivityNotFoundException) {
    false
}
