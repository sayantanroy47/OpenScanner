// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osViewModel

/**
 * A place the share sheet offers under "Saved places" (Milestone R, R.9): a destination the queue sends in the background, an app the
 * file is handed to (email), or a profile. The queue's places can wait in Sending; the hand-off cannot.
 */
data class SavedPlace(
    /** The id a choice is kept under and a send is queued under: a destination id, or `profile:<id>` for a profile. */
    val id: String,
    val name: String,
    val icon: ImageVector?,
    /** True for a place the queue sends (it can wait in Sending); false for an app the file is handed to. */
    val queued: Boolean,
    /** True when a send to this place is held for Wi-Fi or charging under the settings, so its row says it waits in Sending. */
    val waits: Boolean = false,
)

/** The places this state offers: the profiles first, as the old row listed them, then each destination in its order. */
fun SendTargetsState.savedPlaces(context: Context): List<SavedPlace> =
    profiles.map {
        SavedPlace(id = it.destinationId, name = it.name, icon = null, queued = true, waits = it.destinationId in holdingIds)
    } +
        targets.map { target ->
            SavedPlace(
                id = target.info.id,
                name = target.info.label(context),
                icon = target.info.icon,
                queued = target is SendTarget.Upload,
                waits = target.info.id in holdingIds,
            )
        }

/**
 * A send to a saved place, asking for notification permission the first time one is queued (FR-SND-007). The returned function takes the
 * place and the choice to keep, if any, and queues the send for [documentId] once the question is answered (R.fix1: a tap sends at once).
 *
 * [onQueued] runs with the place and what was queued, once a new send is started, so the sheet can offer Undo for it. Whatever the
 * answer, the send the person chose goes ahead; a refusal only means its notifications are not shown.
 *
 * POST_NOTIFICATIONS is API 33. Before that it is never asked for: NotificationPermission.shouldAsk takes the API level, which lint
 * cannot follow into, and a check of an unknown permission there only answers "not granted", which shouldAsk then ignores.
 */
@SuppressLint("InlinedApi")
@Composable
fun rememberPlaceSender(
    documentId: DocumentId,
    onQueued: (SavedPlace, QueuedSend) -> Unit,
): (SavedPlace, PlaceDefault?) -> Unit {
    val viewModel = osViewModel<SendTargetsViewModel>(key = "send-targets")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Kept in the saved state: a rotation or a process death while the notification question is up must not drop the send the person chose.
    var waiting by rememberSaveable(stateSaver = PendingSendSaver) { mutableStateOf<PendingSend?>(null) }
    val askForNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        viewModel.markNotificationsAsked()
        waiting?.let { viewModel.send(documentId, it.place.id, it.choice) { queued -> onQueued(it.place, queued) } }
        waiting = null
    }
    return { place, choice ->
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (NotificationPermission.shouldAsk(Build.VERSION.SDK_INT, granted, state.notificationsAsked)) {
            waiting = PendingSend(place, choice)
            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.send(documentId, place.id, choice) { queued -> onQueued(place, queued) }
        }
    }
}

/** A send waiting for the notification question to be answered. */
private data class PendingSend(val place: SavedPlace, val choice: PlaceDefault?)

/**
 * A waiting send as the saved state keeps it. Only what the send needs is kept: the place's id, name and kind, and the format and size
 * the person chose. The place's icon is for its row, which the answer does not draw, so it is not kept.
 */
private val PendingSendSaver: Saver<PendingSend?, Any> = listSaver<PendingSend?, Any>(
    save = { send ->
        send?.let {
            listOf<Any>(
                it.place.id,
                it.place.name,
                it.place.queued,
                it.place.waits,
                it.choice != null,
                it.choice?.format?.id.orEmpty(),
                it.choice?.presetId.orEmpty(),
            )
        } ?: emptyList()
    },
    restore = { list ->
        // Nothing was waiting: the empty list stands for none.
        if (list.isEmpty()) return@listSaver null
        val choice = if (list[4] as Boolean) {
            PlaceDefault(ExportFormat.fromId(list[5] as String), (list[6] as String).ifEmpty { null })
        } else {
            null
        }
        PendingSend(
            place = SavedPlace(
                id = list[0] as String,
                name = list[1] as String,
                icon = null,
                queued = list[2] as Boolean,
                waits = list[3] as Boolean,
            ),
            choice = choice,
        )
    },
)

/**
 * The saved places as rows (R.fix1): a tap on the row sends at once with the place's saved format and size, and the "Change" button
 * opens the adjust step for it. A row is inert while [enabled] is false.
 */
@Composable
fun SavedPlaceRows(
    places: List<SavedPlace>,
    onSend: (SavedPlace) -> Unit,
    onChange: (SavedPlace) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(modifier.fillMaxWidth()) {
        places.forEach { place ->
            OsListRow(
                title = place.name,
                leading = place.icon,
                subtitle = if (place.queued && place.waits) stringResource(R.string.os_feature_sendto_impl_waits_in_sending) else null,
                trailing = {
                    val changeLabel = stringResource(R.string.os_feature_sendto_impl_cd_change_place, place.name)
                    OsTextButton(
                        // What it changes, not a bare "Change" four times over.
                        text = stringResource(R.string.os_feature_sendto_impl_place_format),
                        onClick = { onChange(place) },
                        enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = changeLabel },
                    )
                },
                onClick = if (enabled) ({ onSend(place) }) else null,
            )
        }
    }
}

/** The line under the sheet for a send's outcome. The keys are [SendTargetsViewModel]'s. */
@Composable
fun SendOutcomeText(key: String) {
    Text(
        text = stringResource(sendOutcomeRes(key)),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** The words for a send's outcome. An unknown key reads as "no destination", the one a person can act on. */
internal fun sendOutcomeRes(key: String): Int = when (key) {
    SendTargetsViewModel.MESSAGE_QUEUED -> R.string.os_feature_sendto_impl_send_queued
    SendTargetsViewModel.MESSAGE_ALREADY_SENT -> R.string.os_feature_sendto_impl_send_already_sent
    SendTargetsViewModel.MESSAGE_NO_DOCUMENT -> R.string.os_feature_sendto_impl_document_missing
    SendTargetsViewModel.MESSAGE_NO_FOLDER -> R.string.os_feature_sendto_impl_send_no_folder
    SendTargetsViewModel.MESSAGE_MOVE_FAILED -> R.string.os_feature_sendto_impl_reason_move_failed
    else -> R.string.os_feature_sendto_impl_send_no_destination
}
