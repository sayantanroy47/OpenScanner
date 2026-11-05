// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsCodeGrid
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel

/**
 * One card (M2 6.6, FR-LIB-016): its code drawn for a till, its picture, and its sensitive switch.
 *
 * A sensitive card shows a lock, not its contents, until the app lock is passed on this visit. The title is hidden too, because a
 * title can be the thing the lock is protecting.
 */
@Composable
fun CardScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<CardViewModel>(
        key = "card-${documentId.value}",
        extras = documentId.asCardExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    val removedMessage = stringResource(R.string.os_feature_shelves_impl_card_removed)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    // Taken off the shelf at once: the screen closes, and the snackbar behind it offers the card back (A9c-018). The Undo is a plain
    // suspend call on the view model, so it still works after the screen has gone.
    LaunchedEffect(state.removed) {
        val removal = state.removed ?: return@LaunchedEffect
        undoHost?.showUndo(removedMessage, undoLabel) { viewModel.putBackOnShelf(removal) }
        onBack()
    }
    CardContent(
        state = state,
        onDismissError = { viewModel.onAction(CardAction.DismissError) },
        onBack = onBack,
        onUnlock = { viewModel.onAction(CardAction.Unlock) },
        onToggleSensitive = { viewModel.onAction(CardAction.ToggleSensitive) },
        onRemove = { viewModel.onAction(CardAction.RemoveFromShelf) },
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

/** The card's body, given its state as a value, so it can be drawn without a ViewModel (the screenshot tests draw it this way). */
@Composable
internal fun CardContent(
    state: CardUiState,
    onBack: () -> Unit,
    onUnlock: () -> Unit,
    onToggleSensitive: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
    onDismissError: (() -> Unit)? = null,
    /** Takes the card off the shelf; the button is not drawn when this is not given. */
    onRemove: (() -> Unit)? = null,
) {
    val document = state.document
    val title = when {
        document == null -> stringResource(R.string.os_feature_shelves_impl_card_title)
        state.locked -> stringResource(R.string.os_feature_shelves_impl_card_locked_title)
        else -> document.title
    }
    OsWorkbenchListFrame(
        title = title,
        onBack = onBack,
        modifier = modifier,
    ) { contentModifier ->
        // Scrolls: a code and a picture together are taller than a small screen at a large font, and the frame does not scroll for its body.
        Column(contentModifier.padding(horizontal = 22.dp).verticalScroll(rememberScrollState())) {
            OsBanner(visible = state.failed, onDismiss = onDismissError) {
                Text(
                    text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                    modifier = Modifier.padding(16.dp),
                )
            }
            when {
                state.loaded && document == null -> OsEmptyState(
                    title = stringResource(R.string.os_feature_shelves_impl_card_gone_title),
                    message = stringResource(R.string.os_feature_shelves_impl_card_gone_message),
                    icon = OsIcons.IdCard,
                )

                state.locked -> OsEmptyState(
                    title = stringResource(R.string.os_feature_shelves_impl_card_locked_title),
                    message = stringResource(
                        if (state.lockSet) {
                            R.string.os_feature_shelves_impl_card_locked_message
                        } else {
                            R.string.os_feature_shelves_impl_card_needs_lock
                        },
                    ),
                    icon = OsIcons.Shield,
                    action = if (state.lockSet) {
                        unlockAction(onUnlock)
                    } else {
                        null
                    },
                )

                document != null -> CardBody(
                    document = document,
                    state = state,
                    onToggleSensitive = onToggleSensitive,
                    onOpenDocument = { onOpenDocument(document.id) },
                    onRemove = onRemove,
                )
            }
        }
    }
}

@Composable
private fun CardBody(
    document: Document,
    state: CardUiState,
    onToggleSensitive: () -> Unit,
    onOpenDocument: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val kind = stringResource(cardKindLabel(document.sourceMode))
    Row(Modifier.fillMaxWidth()) {
        PageThumbnail(
            path = document.coverThumbPath,
            contentDescription = stringResource(R.string.os_feature_shelves_impl_card_picture, document.title),
            modifier = Modifier.size(width = 96.dp, height = 128.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.padding(top = 4.dp)) {
            Text(text = kind, style = MaterialTheme.typography.bodyMedium, color = OsTheme.colors.inkMuted)
        }
    }
    Spacer(Modifier.height(20.dp))
    val code = state.code
    if (code != null) {
        val (_, grid) = code
        OsCodeGrid(
            width = grid.width,
            height = grid.height,
            isDark = grid::isDark,
            description = stringResource(R.string.os_feature_shelves_impl_card_code_description, state.codeText.orEmpty()),
        )
        Spacer(Modifier.height(8.dp))
        Text(text = state.codeText.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = OsTheme.colors.ink)
    } else {
        Text(
            text = stringResource(R.string.os_feature_shelves_impl_card_no_code),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.inkMuted,
        )
    }
    Spacer(Modifier.height(20.dp))
    OsSwitchRow(
        title = stringResource(R.string.os_feature_shelves_impl_card_sensitive_title),
        subtitle = stringResource(
            if (state.lockSet) {
                R.string.os_feature_shelves_impl_card_sensitive_hint
            } else {
                R.string.os_feature_shelves_impl_card_needs_lock
            },
        ),
        checked = document.sensitive,
        onCheckedChange = { onToggleSensitive() },
        enabled = state.lockSet || document.sensitive,
    )
    Spacer(Modifier.height(12.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_shelves_impl_card_open_document),
        onClick = onOpenDocument,
    )
    if (onRemove != null) {
        OsTextButton(
            text = stringResource(R.string.os_feature_shelves_impl_card_remove),
            onClick = onRemove,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The unlock button, as the empty state's action. Its own function so the composable lambda has one explicit type. */
private fun unlockAction(onUnlock: () -> Unit): @Composable () -> Unit = {
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_shelves_impl_card_unlock),
        onClick = onUnlock,
    )
}

private fun DocumentId.asCardExtras(): CreationExtras =
    MutableCreationExtras().apply { set(CardViewModel.CARD_ID, this@asCardExtras) }
