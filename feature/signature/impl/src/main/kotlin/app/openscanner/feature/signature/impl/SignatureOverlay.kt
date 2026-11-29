// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.launch
import app.openscanner.feature.signature.impl.R as SignatureR

/**
 * The signature layer, drawn over the viewer's pages (M3 3.4, FR-SIG-003 and FR-SIG-004).
 *
 * It is a [ViewerPageOverlay], so the viewer has no knowledge of signatures: Metro adds this layer to the set the viewer draws, and the
 * layer asks the viewer where each page is. The bar of controls sits above the viewer's own chrome, the library and the maker open as
 * panels over the pages, and a touch the layer does not claim falls through to the pages beneath.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SignatureViewerOverlay : ViewerPageOverlay {
    @Composable
    override fun Overlay(context: ViewerOverlayContext, modifier: Modifier) {
        SignatureLayer(context = context, modifier = modifier)
    }
}

/** The layer for one document: its placements over the visible pages, its bar, and whichever sheet is open. */
@Composable
internal fun SignatureLayer(
    context: ViewerOverlayContext,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<SignatureOverlayViewModel>(
        extras = extrasOf(context.documentId),
        key = "signature-overlay-${context.documentId.value}",
    )
    // Annotate mode owns the pages while it is on: the signature layer closes its sheets and drops its selection, and draws nothing
    // until the pages are its own again (mutual exclusion with 3.3's annotate overlay).
    LaunchedEffect(context.suspended) {
        if (context.suspended) {
            viewModel.onAction(SignatureOverlayAction.CloseSheet)
            viewModel.onAction(SignatureOverlayAction.CancelFinalize)
            viewModel.onAction(SignatureOverlayAction.Select(null))
        }
    }
    if (!context.suspended) {
        SignatureLayerPage(context = context, viewModel = viewModel, modifier = modifier)
    }
}

@Composable
private fun SignatureLayerPage(
    context: ViewerOverlayContext,
    viewModel: SignatureOverlayViewModel,
    modifier: Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onAction = viewModel::onAction
    val pageCount = context.pageCount
    // The layer tells the model how many pages there are, so a placement on a page that is gone is taken off (A12c-032).
    LaunchedEffect(pageCount) {
        if (pageCount > 0) viewModel.onAction(SignatureOverlayAction.PruneOutOfRange(pageCount))
    }
    val scope = rememberCoroutineScope()
    val activityContext = LocalContext.current
    val confirmTitle = stringResource(SignatureR.string.os_feature_signature_impl_confirm_use_title)
    val confirmSubtitle = stringResource(SignatureR.string.os_feature_signature_impl_confirm_use_subtitle)
    val confirmCancel = stringResource(SignatureR.string.os_feature_signature_impl_cancel)
    // Placing a signature or a date is a use of the library, so it goes through the app lock's confirmation when the setting asks for it.
    val confirmThen: (SignatureOverlayAction) -> Unit = { action ->
        scope.launch {
            viewModel.placeAfterConfirmation(activityContext, action, confirmTitle, confirmSubtitle, confirmCancel)
        }
    }
    Box(modifier = modifier) {
        for (placement in state.placements) {
            PlacedSignature(
                placement = placement,
                context = context,
                picture = placement.assetId?.let { state.pictures[it] },
                selected = placement.id == state.selectedId,
                onAction = onAction,
            )
        }
        val sheet = state.sheet
        if (sheet == SignatureSheet.LIBRARY) {
            SignatureLibrarySheet(
                state = state,
                context = context,
                onAction = onAction,
                confirmThen = confirmThen,
                // Above the viewer's own controls, like the bar: aligned to the bottom alone, the sheet's buttons (New signature,
                // Date stamp) were drawn under the page slider and the view modes, and no signature could be made.
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = CONTROLS_CLEARANCE),
            )
        } else if (sheet == SignatureSheet.CREATE) {
            SignatureMakerSheet(
                state = state,
                onAction = onAction,
                glass = context.glass,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = CONTROLS_CLEARANCE),
            )
        } else if (state.placements.isNotEmpty() || state.writing || state.notice != null) {
            // The bar is for what is placed. With nothing placed it said "Nothing is placed yet" under the viewer's own controls,
            // which are taller than it stands: its words showed through their glass as a ghost line (round 4). Signing starts
            // from Fill and sign.
            SignatureBar(
                state = state,
                context = context,
                pageCount = pageCount,
                onAction = onAction,
                glass = context.glass,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = CONTROLS_CLEARANCE),
            )
        }
        if (state.confirming) {
            ConfirmFinalize(
                glass = context.glass,
                onAction = onAction,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = CONTROLS_CLEARANCE),
            )
        }
    }
}

/** The bar of controls: sign, what is placed, the removal of the selected one, and writing the placements into the document. */
@Composable
internal fun SignatureBar(
    state: SignatureOverlayState,
    context: ViewerOverlayContext,
    pageCount: Int,
    onAction: (SignatureOverlayAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val chosen = state.placements.firstOrNull { it.id == state.selectedId }
            if (chosen != null && !state.writing) {
                ColourRow(
                    current = chosen.colourRgb,
                    onPick = { rgb -> onAction(SignatureOverlayAction.SetColour(chosen.id, rgb)) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                )
            }
            val notice = state.notice
            if (notice != null) {
                NoticeLine(notice = notice, onAction = onAction)
            }
            // The count on its own line and the buttons under it: in one row with Remove, Sign and Write into document, "1 placed"
            // was squeezed to a letter per line on a 360 dp phone.
            Text(
                text = when {
                    state.writing -> stringResource(SignatureR.string.os_feature_signature_impl_busy)

                    state.placements.isEmpty() -> stringResource(SignatureR.string.os_feature_signature_impl_nothing_placed)

                    else -> pluralStringResource(
                        SignatureR.plurals.os_feature_signature_impl_placed_count,
                        state.placements.size,
                        state.placements.size,
                    )
                },
                style = AppType.metadata,
                color = if (state.writing) OsTheme.colors.ink else OsTheme.colors.inkMuted,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val selected = state.selectedId
                if (selected != null && !state.writing) {
                    OsSecondaryButton(
                        text = stringResource(SignatureR.string.os_feature_signature_impl_remove),
                        onClick = { onAction(SignatureOverlayAction.Remove(selected)) },
                    )
                }
                OsSecondaryButton(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_sign),
                    onClick = { onAction(SignatureOverlayAction.OpenSheet(SignatureSheet.LIBRARY)) },
                    enabled = !state.writing && pageCount > 0,
                )
                if (state.placements.isNotEmpty()) {
                    OsPrimaryButton(
                        text = stringResource(SignatureR.string.os_feature_signature_impl_finalize),
                        onClick = { onAction(SignatureOverlayAction.AskFinalize) },
                        enabled = !state.writing,
                    )
                }
            }
        }
    }
}

/** The question before Finalize: a version is kept first, and the change is then part of the page. */
@Composable
private fun ConfirmFinalize(
    glass: GlassState,
    onAction: (SignatureOverlayAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = stringResource(SignatureR.string.os_feature_signature_impl_confirm_title),
                style = AppType.sectionHeader,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(SignatureR.string.os_feature_signature_impl_confirm_body),
                style = AppType.metadata,
                color = OsTheme.colors.inkMuted,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsSecondaryButton(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_cancel),
                    onClick = { onAction(SignatureOverlayAction.CancelFinalize) },
                )
                OsPrimaryButton(
                    text = stringResource(SignatureR.string.os_feature_signature_impl_confirm_action),
                    onClick = { onAction(SignatureOverlayAction.Finalize) },
                )
            }
        }
    }
}

/**
 * A notice the layer says once, in whichever panel is open: the bar, the library or the maker. A tap dismisses it, and a screen reader
 * reads it out when it appears, since the action that caused it (Save, Write) gives no other sign.
 */
@Composable
internal fun NoticeLine(
    notice: SignatureNotice,
    onAction: (SignatureOverlayAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val failed = notice == SignatureNotice.NO_INK || notice == SignatureNotice.UNREADABLE ||
        notice == SignatureNotice.MAKE_FAILED || notice == SignatureNotice.NO_CAMERA ||
        notice == SignatureNotice.FINALIZE_FAILED || notice == SignatureNotice.CHANGE_FAILED
    // The whole line is the dismiss target, and it is at least a 48 dp touch target (R11c-004): a one-line notice alone is about 24 dp.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable { onAction(SignatureOverlayAction.DismissNotice) }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = noticeText(notice),
            style = AppType.metadata,
            color = if (failed) OsTheme.colors.error else OsTheme.colors.inkMuted,
        )
    }
}

@Composable
private fun noticeText(notice: SignatureNotice): String = when (notice) {
    SignatureNotice.SAVED -> stringResource(SignatureR.string.os_feature_signature_impl_saved)
    SignatureNotice.NO_INK -> stringResource(SignatureR.string.os_feature_signature_impl_no_ink)
    SignatureNotice.UNREADABLE -> stringResource(SignatureR.string.os_feature_signature_impl_picture_unreadable)
    SignatureNotice.MAKE_FAILED -> stringResource(SignatureR.string.os_feature_signature_impl_maker_failed)
    SignatureNotice.NO_CAMERA -> stringResource(SignatureR.string.os_feature_signature_impl_no_camera)
    SignatureNotice.NOTHING_PLACED -> stringResource(SignatureR.string.os_feature_signature_impl_nothing_placed)
    SignatureNotice.FINALIZED -> stringResource(SignatureR.string.os_feature_signature_impl_finalized)
    SignatureNotice.FINALIZE_FAILED -> stringResource(SignatureR.string.os_feature_signature_impl_finalize_failed)
    SignatureNotice.PLACEMENTS_PRUNED -> stringResource(SignatureR.string.os_feature_signature_impl_placements_pruned)
    SignatureNotice.CHANGE_FAILED -> stringResource(SignatureR.string.os_feature_signature_impl_change_failed)
}

private fun extrasOf(documentId: DocumentId): CreationExtras = MutableCreationExtras().apply {
    set(SignatureOverlayViewModel.DOCUMENT_ID, documentId)
}

private val BAR_INSET = 12.dp
// The theme's radius is read in composition, so the shape is a composable getter rather than a constant.
private val BAR_SHAPE: RoundedCornerShape @Composable get() = RoundedCornerShape(OsTheme.shape.panel)

/** The bar sits above the viewer's bottom bar, which is this tall with its inset. */
private val CONTROLS_CLEARANCE = 96.dp
