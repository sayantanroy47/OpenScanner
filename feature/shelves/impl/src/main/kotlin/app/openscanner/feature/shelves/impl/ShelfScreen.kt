// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.SourceMode
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osViewModel

/**
 * The IDs & Cards shelf (M2 6.6, FR-LIB-016): the cards the person captured, one row each.
 *
 * Reached from Home's tile for the shelf (FR-UX-013). A card is two taps from Home: the tile, then the card. A sensitive card is
 * marked on its row and asks for the lock on its own screen.
 */
@Composable
fun ShelfScreen(
    onBack: () -> Unit,
    onOpenCard: (DocumentId) -> Unit,
    onOpenPeople: () -> Unit,
    onOpenKits: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<ShelfViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    ShelfContent(
        state = state,
        onDismissError = { viewModel.onAction(ShelfAction.DismissError) },
        onBack = onBack,
        onTogglePinned = { viewModel.onAction(ShelfAction.TogglePinned) },
        onOpenCard = onOpenCard,
        onOpenPeople = onOpenPeople,
        onOpenKits = onOpenKits,
        modifier = modifier,
    )
}

/** The shelf's body, given its state as a value, so it can be drawn without a ViewModel (the screenshot tests draw it this way). */
@Composable
internal fun ShelfContent(
    state: ShelfUiState,
    onBack: () -> Unit,
    onTogglePinned: () -> Unit,
    onOpenCard: (DocumentId) -> Unit,
    onOpenPeople: () -> Unit,
    onOpenKits: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissError: (() -> Unit)? = null,
) {
    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_shelves_impl_shelf_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_shelves_impl_shelf_subtitle),
        actions = {
            OsIconButton(
                icon = OsIcons.Pin,
                contentDescription = stringResource(
                    if (state.pinned) R.string.os_feature_shelves_impl_unpin_home else R.string.os_feature_shelves_impl_pin_home,
                ),
                onClick = onTogglePinned,
                selected = state.pinned,
            )
        },
    ) { contentModifier ->
        Column(contentModifier) {
            OsBanner(visible = state.failed, onDismiss = onDismissError) {
                Text(
                    text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                    modifier = Modifier.padding(16.dp),
                )
            }
            if (state.loaded && state.cards.isEmpty()) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_shelves_impl_shelf_empty_title),
                    message = stringResource(R.string.os_feature_shelves_impl_shelf_empty_message),
                    icon = OsIcons.IdCard,
                )
            }
            // The list takes the space the chips below do not, so a long shelf still leaves People and Kits on screen.
            LazyColumn(Modifier.weight(1f)) {
                items(state.cards, key = { it.id.value }) { card ->
                    CardRow(card = card, onClick = { onOpenCard(card.id) })
                }
            }
            // Wraps, as the kits screen's chips do: side by side in one row, a large font squeezes each label until it breaks mid-word.
            FlowRow(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsChip(text = stringResource(R.string.os_feature_shelves_impl_people_link), onClick = onOpenPeople)
                OsChip(text = stringResource(R.string.os_feature_shelves_impl_kits_link), onClick = onOpenKits)
            }
        }
    }
}

@Composable
private fun CardRow(card: Document, onClick: () -> Unit) {
    val kind = stringResource(cardKindLabel(card.sourceMode))
    // A sensitive card's title can be the thing the lock protects, so the shelf shows the mark and the kind, as the card's own screen does.
    OsListRow(
        title = if (card.sensitive) stringResource(R.string.os_feature_shelves_impl_card_locked_title) else card.title,
        subtitle = kind,
        leading = OsIcons.IdCard,
        trailing = if (card.sensitive) ({ LockMark() }) else null,
        onClick = onClick,
    )
}

@Composable
private fun LockMark() {
    OsIcon(
        icon = OsIcons.Shield,
        contentDescription = stringResource(R.string.os_feature_shelves_impl_card_locked),
        tint = OsTheme.colors.inkMuted,
    )
}

/** The name a card's kind is given on a row: the capture mode that made it. */
@StringRes
internal fun cardKindLabel(mode: SourceMode): Int = when (mode) {
    SourceMode.ID_CARD -> R.string.os_feature_shelves_impl_kind_id_card
    SourceMode.PASSPORT -> R.string.os_feature_shelves_impl_kind_passport
    SourceMode.BUSINESS_CARD -> R.string.os_feature_shelves_impl_kind_business_card
    SourceMode.BARCODE -> R.string.os_feature_shelves_impl_kind_code
    else -> R.string.os_feature_shelves_impl_kind_document
}
