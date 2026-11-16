// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.BarcodeScan
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.barcode.BarcodeContent
import app.openscanner.engine.barcode.BarcodeContentParser
import app.openscanner.engine.barcode.Symbology
import app.openscanner.feature.camera.impl.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** One delete just sent to Trash, for the snackbar's Undo. [token] tells two deletes in a row apart. */
data class TrashedScans(val itemId: TrashItemId, val count: Int, val token: Long)

/**
 * What the history screen reads and does (M1 1.7-09).
 *
 * A delete, of one entry or of the whole list, goes to Trash at once with Undo (Milestone R, Y1 + Y2): the rows go into Trash
 * first, still sealed, then out of the history. The undo is a plain suspend call rather than a launch in this model's scope,
 * so it still puts the entries back after the screen has closed.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class BarcodeHistoryViewModel(
    private val history: BarcodeHistory,
    private val trash: TrashRepository,
) : ViewModel() {
    val scans: StateFlow<List<BarcodeScan>?> = history.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    private val _trashed = MutableStateFlow<TrashedScans?>(null)

    /** The last delete, for its Undo; null once offered. */
    val trashed: StateFlow<TrashedScans?> = _trashed
    private var token = 0L

    /** Deletes one entry to Trash. [title] names its Trash row without its text ("Code read 12 Oct"). */
    fun delete(id: String, title: String) {
        viewModelScope.launchSafely("BarcodeHistoryScreen.delete") {
            moveToTrash(listOf(id), ownerRef = id, title = title) { history.delete(id) }
        }
    }

    /** Deletes every entry to Trash, as one row that Put back restores whole. */
    fun clear(title: String) {
        viewModelScope.launchSafely("BarcodeHistoryScreen.clear") { moveToTrash(null, ownerRef = ALL, title = title) { history.clear() } }
    }

    /** The snackbar's Undo. */
    suspend fun putBack(itemId: TrashItemId): Boolean = trash.putBack(itemId)

    fun undoOffered() {
        _trashed.value = null
    }

    private suspend fun moveToTrash(ids: List<String>?, ownerRef: String, title: String, remove: suspend () -> Unit) {
        // Sealing and writing to Trash can fail too (a full disk, a row that will not open). Nothing may escape this launch, which
        // has no handler: a failure leaves the entries where they were.
        val payload = guardedWrite { history.trashPayload(ids) } ?: return
        val item = guardedWrite {
            trash.add(kind = TrashKinds.BARCODE_SCAN, ownerRef = ownerRef, title = title, payload = payload)
        } ?: return
        // The two writes are in different stores with no transaction between them. A removal that fails takes the Trash
        // row back out, so the entries are not both in the history and in Trash, where Put back would write them twice.
        try {
            remove()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            guardedWrite { trash.deleteForever(item.id) }
            app.openscanner.core.common.OsLog.w("BarcodeHistory", "not moved to Trash: ${failure::class.simpleName}")
            return
        }
        token++
        _trashed.value = TrashedScans(item.id, history.trashCount(payload), token)
    }

    /** Runs one write; a failure is logged by its class only (a message can carry a code's text) and gives null. */
    private suspend fun <T> guardedWrite(write: suspend () -> T): T? = try {
        write()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        app.openscanner.core.common.OsLog.w("BarcodeHistory", "not moved to Trash: ${failure::class.simpleName}")
        null
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** The owner reference of a whole history in Trash. */
        const val ALL = "all"
    }
}

/**
 * QR and barcode history entries in Trash (Milestone R D3). Put back writes the rows back as they were, still sealed; Delete
 * forever has nothing more to remove, because the Trash row is all that is left of them.
 */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class BarcodeScanTrashHandler(private val history: BarcodeHistory) : TrashKindHandler {
    override val kind: String = TrashKinds.BARCODE_SCAN
    override val labelRes: Int = R.string.os_feature_camera_impl_trash_kind_barcode

    override suspend fun putBack(item: TrashItem): Boolean = history.putBack(item.payload)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

/**
 * What the barcode mode has read, newest first (M1 1.7-09).
 *
 * Each row says what the code was, in the words a person would use - the network's name, the contact's name, the
 * address - and **never shows a Wi-Fi password**: the list is the part of the app most likely to be glanced at over a
 * shoulder. Tapping a row copies the full text; Delete removes it; Clear removes everything, because a scanned boarding
 * pass or a network key is exactly what a person wants to be able to make the app forget.
 */
@Composable
fun BarcodeHistoryScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = osViewModel<BarcodeHistoryViewModel>()
    val scans by viewModel.scans.collectAsStateWithLifecycle()
    val trashed by viewModel.trashed.collectAsStateWithLifecycle()
    val runner = BarcodeActionRunner(LocalContext.current)
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val allTitle = pluralStringResource(R.plurals.os_feature_camera_impl_history_trash_all, scans?.size ?: 0, scans?.size ?: 0)

    // Every delete goes to Trash with Undo (Y1 + Y2); the snackbar counts what went.
    LaunchedEffect(trashed?.token) {
        val went = trashed ?: return@LaunchedEffect
        val message = resources.getQuantityString(R.plurals.os_feature_camera_impl_history_in_trash, went.count, went.count)
        undoHost?.showUndo(message, undoLabel) { viewModel.putBack(went.itemId) }
        viewModel.undoOffered()
    }

    OsScreen(
        title = stringResource(R.string.os_feature_camera_impl_history_title),
        modifier = modifier,
        trailing = {
            if (!scans.isNullOrEmpty()) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_camera_impl_history_clear),
                    onClick = { viewModel.clear(allTitle) },
                    color = OsTheme.colors.error,
                )
            }
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        val list = scans
        Column(contentModifier.fillMaxSize()) {
            when {
                list == null -> Unit

                list.isEmpty() -> OsEmptyState(
                    title = stringResource(R.string.os_feature_camera_impl_history_empty_title),
                    message = stringResource(R.string.os_feature_camera_impl_history_empty_message),
                )

                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { scan ->
                        // The Trash row is named by when the code was read, never by its text: the text stays sealed.
                        val readAt = remember(scan.scannedAtEpochMillis) { whenOf(scan.scannedAtEpochMillis) }
                        val trashTitle = stringResource(R.string.os_feature_camera_impl_history_trash_one, readAt)
                        HistoryRow(
                            scan = scan,
                            onCopy = { runner.run(BarcodeAction.Copy(scan.text)) },
                            onDelete = { viewModel.delete(scan.id, trashTitle) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(scan: BarcodeScan, onCopy: () -> Boolean, onDelete: () -> Unit) {
    val summary = summaryOf(scan)
    // Formatted once per row, not on every recomposition of the list.
    val scannedAt = remember(scan.scannedAtEpochMillis) { whenOf(scan.scannedAtEpochMillis) }
    val whole = remember(scan.text) { isWholeCode(scan.text) }
    // Tapping a row copies its text; the row says so for a moment, so the tap is not taken for a dead one. A Wi-Fi entry kept
    // without its password is not copied, because the copy would be a network with no key: the row says why instead.
    var feedback by remember(scan.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(COPIED_FEEDBACK_MILLIS)
            feedback = null
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                feedback = when {
                    !whole -> R.string.os_feature_camera_impl_history_copy_no_password
                    onCopy() -> R.string.os_feature_camera_impl_barcode_copied
                    else -> null
                }
            }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = summary,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = feedback?.let { stringResource(it) } ?: stringResource(
                    R.string.os_feature_camera_impl_history_row_detail,
                    Symbology.entries.firstOrNull { it.name == scan.symbology }?.label.orEmpty(),
                    scannedAt,
                ),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OsTextButton(text = stringResource(R.string.os_feature_camera_impl_history_delete), onClick = onDelete)
    }
}

/** A line a person can recognise a code by, with no secret in it. */
@Composable
private fun summaryOf(scan: BarcodeScan): String {
    // Parsed once per row: the list recomposes as rows scroll and as one is copied.
    val content = remember(scan.text, scan.symbology) {
        val symbology = Symbology.entries.firstOrNull { it.name == scan.symbology } ?: Symbology.OTHER
        BarcodeContentParser.parse(scan.text, symbology)
    }
    return when (content) {
        // A secured network kept without its password says so, so the row is not taken for a code that had none (A1c-022).
        is BarcodeContent.WiFi -> if (content.passwordNotKept()) {
            stringResource(R.string.os_feature_camera_impl_history_wifi_no_password, content.ssid)
        } else {
            stringResource(R.string.os_feature_camera_impl_barcode_wifi, content.ssid)
        }

        is BarcodeContent.Url -> content.url

        is BarcodeContent.Contact -> content.name ?: stringResource(R.string.os_feature_camera_impl_barcode_contact)

        is BarcodeContent.Payment -> stringResource(R.string.os_feature_camera_impl_barcode_payment)

        else -> content.raw
    }
}

private fun whenOf(epochMillis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))

/** How long a history row says it copied its text. */
private const val COPIED_FEEDBACK_MILLIS = 1_500L
