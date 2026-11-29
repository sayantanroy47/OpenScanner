// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsLog
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsCodeGrid
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.barcode.BarcodeEncoder
import app.openscanner.engine.barcode.EncodableFormat

/** When the screen's lifecycle says the server must stop: the screen is no longer visible, or is going for good. */
internal object TransferLifecycle {
    fun stopsServer(event: Lifecycle.Event): Boolean =
        event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY
}

/**
 * "Send to a computer" (FR-SND-016): choose documents, press Start, and a computer on the same Wi-Fi downloads them in a browser.
 *
 * The server lives exactly as long as this screen is on top and visible. `ON_STOP` (another app, the home screen, the screen
 * turning off) and leaving the screen both stop it, through a [DisposableEffect] that observes the lifecycle; the ViewModel stops
 * it again when it is cleared. While it serves, the screen is kept on, so the phone does not sleep in the middle of a download and
 * stop the server by doing so.
 */
@Composable
fun TransferScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** A document the screen opens with chosen, from its Do more sheet ("Send to a computer"); chosen once. */
    documentId: String? = null,
) {
    val viewModel = osViewModel<TransferViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var preselected by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(documentId) {
        if (documentId != null && !preselected) {
            preselected = true
            viewModel.onAction(TransferAction.Toggle(DocumentId(documentId)))
        }
    }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (TransferLifecycle.stopsServer(event)) viewModel.onAction(TransferAction.Stop)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onAction(TransferAction.Stop)
        }
    }

    val serving = state.phase is TransferPhase.Serving
    val view = LocalView.current
    DisposableEffect(view, serving) {
        view.keepScreenOn = serving
        onDispose { view.keepScreenOn = false }
    }

    val shareTitle = stringResource(R.string.os_feature_transfer_impl_share_title)
    LaunchedEffect(state.shareFiles) {
        val files = state.shareFiles ?: return@LaunchedEffect
        val chooser = runCatching { TransferShare.chooser(context, files, shareTitle) }.getOrNull()
        // A chooser that cannot be opened is said on the screen: the files are ready, so the banner says the sheet did not open.
        val opened = chooser != null && runCatching { context.startActivity(chooser) }
            .onFailure { OsLog.w("Transfer", "No share sheet: ${it.javaClass.simpleName}") }
            .isSuccess
        viewModel.onAction(if (opened) TransferAction.ShareOpened else TransferAction.ShareNotOpened)
    }

    TransferContent(state = state, onAction = viewModel::onAction, onBack = onBack, modifier = modifier)
}

/** The screen's body, given its state as a value, so it can be drawn without a ViewModel. */
@Composable
internal fun TransferContent(
    state: TransferUiState,
    onAction: (TransferAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A list frame (R.14b): the one action at the foot is Start while choosing. A server's Stop sits in its own body, so the
    // frame offers nothing while it serves or prepares.
    val busy = state.phase is TransferPhase.Serving || state.phase is TransferPhase.Preparing
    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_transfer_impl_tool_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_transfer_impl_tool_subtitle),
        job = WorkbenchJob.Ready,
        primaryLabel = if (state.allowed && !busy) stringResource(R.string.os_feature_transfer_impl_start) else null,
        primaryEnabled = state.selected.isNotEmpty() && state.wifi != null,
        onPrimary = if (state.allowed && !busy) ({ onAction(TransferAction.Start) }) else null,
    ) { contentModifier ->
        when {
            !state.allowed -> OsEmptyState(
                title = stringResource(R.string.os_feature_transfer_impl_off_title),
                message = stringResource(R.string.os_feature_transfer_impl_off_message),
                modifier = contentModifier,
                icon = OsIcons.Shield,
            )

            state.phase is TransferPhase.Serving -> ServingBody(state.phase, onAction, contentModifier)

            state.phase is TransferPhase.Preparing -> PreparingBody(state.selected.size, onAction, contentModifier)

            else -> ChoosingBody(state, onAction, contentModifier)
        }
    }
}

@Composable
private fun ChoosingBody(state: TransferUiState, onAction: (TransferAction) -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth()) {
        val ended = state.phase as? TransferPhase.Ended
        OsBanner(visible = ended != null || state.shareFailed || state.shareOpenFailed || state.shareSkipped > 0) {
            Column(Modifier.padding(16.dp)) {
                if (ended != null || state.shareFailed || state.shareOpenFailed) {
                    Text(
                        text = when {
                            ended != null -> stringResource(endMessage(ended.reason))
                            state.shareOpenFailed -> stringResource(R.string.os_feature_transfer_impl_share_not_opened)
                            else -> stringResource(R.string.os_feature_transfer_impl_share_failed)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                // The share went with the documents that could be made into PDFs; the ones that could not are named as left out, not dropped.
                if (state.shareSkipped > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.os_feature_transfer_impl_share_skipped,
                            state.shareSkipped,
                            state.shareSkipped,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OsChip(
                    text = stringResource(R.string.os_feature_transfer_impl_dismiss),
                    onClick = { onAction(TransferAction.Dismiss) },
                )
            }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                text = state.wifi?.let { stringResource(R.string.os_feature_transfer_impl_wifi_on, it.dotted) }
                    ?: stringResource(
                        if (state.wifiWithoutAddress) {
                            R.string.os_feature_transfer_impl_wifi_no_private_address
                        } else {
                            R.string.os_feature_transfer_impl_wifi_none
                        },
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.wifi == null) OsTheme.colors.ink else OsTheme.colors.inkMuted,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.os_feature_transfer_impl_trust_note),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            Spacer(Modifier.height(12.dp))
            OsTextField(
                value = state.query,
                onValueChange = { onAction(TransferAction.Search(it)) },
                label = stringResource(R.string.os_feature_transfer_impl_search_label),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.loaded && state.documents.isEmpty()) {
            OsEmptyState(
                title = stringResource(R.string.os_feature_transfer_impl_empty_title),
                message = stringResource(
                    if (state.query.isBlank()) {
                        R.string.os_feature_transfer_impl_empty_message
                    } else {
                        R.string.os_feature_transfer_impl_no_match
                    },
                ),
                icon = OsIcons.Page,
            )
        }
        LazyColumn(Modifier.weight(1f)) {
            items(state.documents, key = { it.id.value }) { document ->
                DocumentRow(
                    document = document,
                    chosen = document.id in state.selected,
                    onClick = { onAction(TransferAction.Toggle(document.id)) },
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_transfer_impl_share),
                onClick = { onAction(TransferAction.Share) },
                modifier = Modifier.fillMaxWidth(),
                enabled = state.selected.isNotEmpty() && !state.sharing,
                icon = OsIcons.Share,
            )
        }
    }
}

@Composable
private fun DocumentRow(document: Document, chosen: Boolean, onClick: () -> Unit) {
    val chosenLabel = stringResource(R.string.os_feature_transfer_impl_chosen)
    OsListRow(
        title = document.title,
        modifier = Modifier.semantics { selected = chosen },
        subtitle = pluralStringResource(R.plurals.os_feature_transfer_impl_pages, document.pageCount, document.pageCount),
        leading = OsIcons.Page,
        trailing = if (chosen) ({ ChosenMark(chosenLabel) }) else null,
        onClick = onClick,
    )
}

@Composable
private fun ChosenMark(label: String) {
    OsIcon(icon = OsIcons.Check, contentDescription = label, active = true)
}

@Composable
private fun PreparingBody(count: Int, onAction: (TransferAction) -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = pluralStringResource(R.plurals.os_feature_transfer_impl_preparing, count, count),
            style = MaterialTheme.typography.bodyLarge,
            color = OsTheme.colors.ink,
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_transfer_impl_stop),
            onClick = { onAction(TransferAction.Stop) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ServingBody(serving: TransferPhase.Serving, onAction: (TransferAction) -> Unit, modifier: Modifier) {
    val address = serving.url.removeSuffix("/")
    val code = remember(serving.url) { BarcodeEncoder.encode(serving.url, EncodableFormat.QR_CODE) }
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_transfer_impl_open_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.inkMuted,
        )
        Text(text = address, style = MaterialTheme.typography.headlineSmall, color = OsTheme.colors.ink)
        Text(
            text = stringResource(R.string.os_feature_transfer_impl_pin_label),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        // Grouped as "123 456" to read across a room; TalkBack reads it digit by digit.
        val spoken = serving.pin.toList().joinToString(" ")
        val pinDescription = stringResource(R.string.os_feature_transfer_impl_pin_description, spoken)
        Text(
            text = serving.pin.chunked(PIN_GROUP).joinToString(" "),
            modifier = Modifier.semantics { contentDescription = pinDescription },
            style = AppType.code,
            color = OsTheme.colors.ink,
        )
        val fingerprintStart = fingerprintStart(serving.fingerprint)
        if (fingerprintStart.isNotEmpty()) {
            // A10-101: the browser warns about a certificate no authority signed; these characters let the person check that the
            // certificate it shows is this phone's before they go on and type the PIN.
            Text(
                text = stringResource(R.string.os_feature_transfer_impl_fingerprint_label),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            val fingerprintDescription = stringResource(R.string.os_feature_transfer_impl_fingerprint_description, fingerprintStart)
            Text(
                text = fingerprintStart,
                modifier = Modifier.semantics { contentDescription = fingerprintDescription },
                style = AppType.code,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(R.string.os_feature_transfer_impl_fingerprint_note),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
        if (code != null) {
            OsCodeGrid(
                width = code.width,
                height = code.height,
                isDark = code::isDark,
                description = stringResource(R.string.os_feature_transfer_impl_qr_description, address),
            )
        }
        Text(
            text = pluralStringResource(R.plurals.os_feature_transfer_impl_downloads, serving.downloads, serving.downloads),
            style = MaterialTheme.typography.bodyLarge,
            color = OsTheme.colors.ink,
        )
        Text(
            text = stringResource(R.string.os_feature_transfer_impl_offered),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        if (serving.skipped > 0) {
            Text(
                text = pluralStringResource(R.plurals.os_feature_transfer_impl_skipped, serving.skipped, serving.skipped),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.error,
            )
        }
        serving.offered.forEach { title ->
            OsListRow(title = title, leading = OsIcons.Page)
        }
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_transfer_impl_stop),
            onClick = { onAction(TransferAction.Stop) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.os_feature_transfer_impl_stop_note),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
    }
}

@StringRes
private fun endMessage(reason: TransferEnd): Int = when (reason) {
    TransferEnd.STOPPED -> R.string.os_feature_transfer_impl_end_stopped
    TransferEnd.IDLE -> R.string.os_feature_transfer_impl_end_idle
    TransferEnd.TIME_LIMIT -> R.string.os_feature_transfer_impl_end_time_limit
    TransferEnd.TOO_MANY_PINS -> R.string.os_feature_transfer_impl_end_pins
    TransferEnd.WIFI_LOST -> R.string.os_feature_transfer_impl_end_wifi_lost
    TransferEnd.NO_WIFI -> R.string.os_feature_transfer_impl_end_no_wifi
    TransferEnd.EXPORT_FAILED -> R.string.os_feature_transfer_impl_end_export_failed
    TransferEnd.START_FAILED -> R.string.os_feature_transfer_impl_end_start_failed
}

/**
 * The first [FINGERPRINT_PAIRS] hex pairs of a `3F:9A:...` fingerprint, spaced: "3F 9A 1C 00 42 7E B5 D1". Browsers write the
 * fingerprint with colons, spaces or nothing between the pairs, so the person compares characters, and 16 of them (64 bits) cannot
 * be matched by a certificate made up during the session. Empty when there is no fingerprint.
 */
internal fun fingerprintStart(fingerprint: String): String =
    fingerprint.split(':').filter { it.isNotBlank() }.take(FINGERPRINT_PAIRS).joinToString(" ")

private const val PIN_GROUP = 3
private const val FINGERPRINT_PAIRS = 8
