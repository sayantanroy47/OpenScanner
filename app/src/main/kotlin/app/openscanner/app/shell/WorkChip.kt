// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsProgressBar
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.work.FailReason
import app.openscanner.core.domain.work.WaitReason
import app.openscanner.core.domain.work.WorkAction
import app.openscanner.core.domain.work.WorkCounts
import app.openscanner.core.domain.work.WorkItem
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkLedger
import app.openscanner.core.domain.work.WorkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/*
 * The work chip and its sheet (Milestone R, P2): one glass chip at the top of the dock tabs while anything runs or has failed, and
 * one sheet that lists every job with its document, its real number and what can be done about it.
 */

/**
 * The chip's ring: the mean progress of the running jobs that report a count, from 0 to 1. Zero while none does, so the ring shows its
 * track only. Waiting and queued jobs are not working, so they do not move the ring (D5-007). Pure, so the rule is tested without a window.
 */
internal fun workChipRing(items: List<WorkItem>): Float {
    val fractions = items.filter { it.state == WorkState.Running }.mapNotNull { it.progress?.fraction }
    return if (fractions.isEmpty()) 0f else fractions.average().toFloat().coerceIn(0f, 1f)
}

/** The ledger keys of every failed job, whether or not the person has dismissed it (A13a-022). */
internal fun failedKeysOf(items: List<WorkItem>): Set<String> =
    items.filter { it.state is WorkState.Failed }.mapTo(mutableSetOf()) { it.key }

/**
 * The failed jobs the person has not dismissed from the failed chip, as their ledger keys (A13a-022). Pure, so the rule is tested
 * without a window.
 */
internal fun unacknowledgedFailureKeys(items: List<WorkItem>, dismissed: Set<String>): Set<String> =
    failedKeysOf(items) - dismissed

/**
 * Whether the failed chip shows (A13a-022): on a screen with no dock, where the work chip is not drawn, while a failure is not yet
 * dismissed. Never on the camera or a return review, which are full-screen tasks of their own.
 */
internal fun failedChipShows(dockShown: Boolean, cameraOrReview: Boolean, unacknowledged: Int): Boolean =
    !dockShown && !cameraOrReview && unacknowledged > 0

/**
 * The ledger's items with the failures the person has dismissed taken out: the work chip counts these, and the sheet lists these. A job
 * that is still running or waiting is never taken out. Without this, a failure dismissed on the failed row stayed on the dock's chip
 * ("1 failed") on every other screen, and nothing on the dock could clear it (DT2-029).
 */
internal fun itemsNotDismissed(items: List<WorkItem>, dismissed: Set<String>): List<WorkItem> =
    items.filterNot { it.state is WorkState.Failed && it.key in dismissed }

/**
 * Whether the failed row has been shown for its normal message time and is now out of the way (DT2-029). It is not dismissed: the failure
 * stays on the chip and the sheet until the person deals with it. The row comes back only when a different set of failures arrives.
 */
internal fun failedRowExpiredFor(unacknowledged: Set<String>, expiredFor: Set<String>): Boolean =
    unacknowledged.isNotEmpty() && unacknowledged == expiredFor

/**
 * The chip a failure shows on a screen with no dock (a document, a viewer), in [FailedRow] (A13a-022): a red "N failed" that opens the
 * work sheet, and a close control that acknowledges the failures it shows. Each failure stays on the sheet until it is dealt with.
 */
@Composable
internal fun FailedChip(
    failed: Int,
    glassState: GlassState,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        state = glassState,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(percent = 50),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = pluralStringResource(R.plurals.os_app_work_chip_failed, failed, failed),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            )
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_app_work_chip_dismiss),
                onClick = onDismiss,
            )
        }
    }
}

/**
 * The failed chip as a row of its own, under the status bar, at the end (D5-037). A screen with no dock draws its header from the top,
 * so a chip laid over it covered the header's icons and titles; the row takes its own line instead. The shell gives the screen below the
 * row the status bar's inset already taken here, so the screen does not pad for it a second time (see `ShellBody`).
 */
@Composable
internal fun FailedRow(
    failed: Int,
    glassState: GlassState,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        FailedChip(failed = failed, glassState = glassState, onOpen = onOpen, onDismiss = onDismiss)
    }
}

/**
 * The work chip: a ring, and "3 working" or, with nothing running, "1 failed". It stands on the dock, above the bar (D5-007): a chip
 * over the top of a screen covered its titles and its controls.
 */
@Composable
internal fun WorkChip(
    counts: WorkCounts,
    ring: Float,
    glassState: GlassState,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = counts.active
    val failed = counts.failed
    val ringColor = OsTheme.colors.accent
    val failedColor = OsTheme.colors.error
    val spoken = if (failed > 0 && active > 0) {
        pluralStringResource(R.plurals.os_app_work_chip_a11y, active, active, failed)
    } else if (failed > 0) {
        pluralStringResource(R.plurals.os_app_work_chip_failed, failed, failed)
    } else {
        pluralStringResource(R.plurals.os_app_work_chip_working, active, active)
    }
    GlassSurface(
        state = glassState,
        modifier = modifier
            // The chip's own height is 34 dp; the whole chip is the tap target, so it is held to the 48 dp minimum.
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = spoken },
        shape = RoundedCornerShape(percent = 50),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(18.dp)) {
                val stroke = 2.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = ringColor.copy(alpha = 0.22f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke),
                )
                if (ring > 0f) {
                    drawArc(
                        color = if (failed > 0) failedColor else ringColor,
                        startAngle = -90f,
                        sweepAngle = 360f * ring,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (active > 0) {
                Text(
                    text = pluralStringResource(R.plurals.os_app_work_chip_working, active, active),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = pluralStringResource(R.plurals.os_app_work_chip_failed, failed, failed),
                    color = failedColor,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            if (active > 0 && failed > 0) {
                Spacer(Modifier.width(8.dp))
                // The danger dot: a failure is waiting while work runs.
                Canvas(Modifier.size(7.dp)) { drawCircle(color = failedColor) }
            }
        }
    }
}

/**
 * The sheet that lists every job, in the ledger's order: failures first, then what runs, waits and is queued, then what is done.
 * Stop, Send now and Try again go to the ledger, which carries each out through the source that reported it.
 */
@Composable
internal fun WorkSheet(
    ledger: WorkLedger,
    /**
     * Where an action runs. Not the composition's scope: the sheet leaves composition the moment it is dismissed, and that would
     * cancel a Stop or a Send now that is still under way. The app's process scope outlives the sheet.
     */
    actionScope: CoroutineScope,
    /** The failures the person has dismissed: they are not listed. */
    dismissed: Set<String>,
    /** Dismisses one failure by its ledger key (DT2-029); the failure is taken off the sheet and the chip count. */
    onDismissFailure: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Read here, not passed in: the sheet is opened from either chip, and the shell does not need the items for that.
    val allItems: List<WorkItem> by ledger.items.collectAsState(initial = emptyList())
    val items = itemsNotDismissed(allItems, dismissed)
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_app_work_sheet_title),
        subtitle = stringResource(R.string.os_app_work_sheet_subtitle),
    ) {
        if (items.isEmpty()) {
            Text(
                text = stringResource(R.string.os_app_work_sheet_empty),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
        items.forEach { item ->
            WorkRow(
                item = item,
                onAction = { action -> actionScope.launch { ledger.perform(item, action) } },
                onDismiss = if (item.state is WorkState.Failed) ({ onDismissFailure(item.key) }) else null,
            )
        }
    }
}

/** One job on the sheet: its kind, its document, a sentence about its state, a real number when there is one, and its actions. */
@Composable
private fun WorkRow(
    item: WorkItem,
    onAction: (WorkAction) -> Unit,
    /** Set for a failed job: the person is done with the failure, so it leaves the sheet and the chip (DT2-029). */
    onDismiss: (() -> Unit)?,
) {
    val failed = item.state is WorkState.Failed
    val tone = if (failed) OsTheme.colors.error else OsTheme.colors.ink
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = kindIcon(item.kind),
            contentDescription = null,
            tint = if (failed) OsTheme.colors.error else OsTheme.colors.inkMuted,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(kindLabel(item.kind)),
                color = tone,
                style = MaterialTheme.typography.bodyLarge,
            )
            item.document?.title?.let { title ->
                Text(
                    text = title,
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stateLine(item),
                color = if (failed) OsTheme.colors.error else OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp),
            )
            item.progress?.let { progress ->
                OsProgressBar(fraction = progress.fraction, modifier = Modifier.padding(top = 6.dp))
            }
        }
        // Stop, Send now, Try again: in the order the sheet names them, each only in the state the ledger offers it.
        WorkAction.entries.filter { it in item.actions }.forEach { action ->
            OsTextButton(
                text = stringResource(actionLabel(action)),
                onClick = { onAction(action) },
            )
        }
        onDismiss?.let {
            OsTextButton(
                text = stringResource(R.string.os_app_work_action_dismiss),
                onClick = it,
            )
        }
    }
}

/** The job's kind as a Fold icon. */
private fun kindIcon(kind: WorkKind): ImageVector = when (kind) {
    WorkKind.READING_TEXT -> OsIcons.Text
    WorkKind.MAKING_SMALLER -> OsIcons.Sliders
    WorkKind.PREPARING_PAGES -> OsIcons.Page
    WorkKind.SENDING -> OsIcons.Share
    WorkKind.BACKUP -> OsIcons.Download
    WorkKind.IMPORT -> OsIcons.Folder
    WorkKind.EXPORT -> OsIcons.Share
    WorkKind.LANGUAGE_PACK -> OsIcons.Language
    WorkKind.RECIPE -> OsIcons.Sliders
    WorkKind.RULES -> OsIcons.Edit
    WorkKind.TRANSFER -> OsIcons.Share
}

private fun kindLabel(kind: WorkKind): Int = when (kind) {
    WorkKind.READING_TEXT -> R.string.os_app_work_kind_reading_text
    WorkKind.MAKING_SMALLER -> R.string.os_app_work_kind_making_smaller
    WorkKind.PREPARING_PAGES -> R.string.os_app_work_kind_preparing_pages
    WorkKind.SENDING -> R.string.os_app_work_kind_sending
    WorkKind.BACKUP -> R.string.os_app_work_kind_backup
    WorkKind.IMPORT -> R.string.os_app_work_kind_import
    WorkKind.EXPORT -> R.string.os_app_work_kind_export
    WorkKind.LANGUAGE_PACK -> R.string.os_app_work_kind_language_pack
    WorkKind.RECIPE -> R.string.os_app_work_kind_recipe
    WorkKind.RULES -> R.string.os_app_work_kind_rules
    WorkKind.TRANSFER -> R.string.os_app_work_kind_transfer
}

private fun actionLabel(action: WorkAction): Int = when (action) {
    WorkAction.STOP -> R.string.os_app_work_action_stop
    WorkAction.SEND_NOW -> R.string.os_app_work_action_send_now
    WorkAction.TRY_AGAIN -> R.string.os_app_work_action_try_again
}

/** The sentence under a job's name: where it is, why it waits, or why it failed. */
@Composable
private fun stateLine(item: WorkItem): String = when (val state = item.state) {
    WorkState.Queued -> stringResource(R.string.os_app_work_state_queued)

    WorkState.Running -> item.progress?.let { progress ->
        stringResource(R.string.os_app_work_state_progress, progress.done, progress.total)
    } ?: stringResource(R.string.os_app_work_state_running)

    // Reading text that waits for the charger is the catching up on older pages, which the person can change; it says so (D3-015).
    is WorkState.Waiting -> if (item.kind == WorkKind.READING_TEXT && state.reason == WaitReason.CHARGING) {
        stringResource(R.string.os_app_work_state_charging_reading)
    } else {
        stringResource(waitLabel(state.reason))
    }

    is WorkState.Failed -> stringResource(failLabel(state.reason))

    is WorkState.Done -> stringResource(R.string.os_app_work_state_done)
}

private fun waitLabel(reason: WaitReason): Int = when (reason) {
    WaitReason.WIFI -> R.string.os_app_work_state_wifi
    WaitReason.NETWORK -> R.string.os_app_work_state_network
    WaitReason.CHARGING -> R.string.os_app_work_state_charging
    WaitReason.SIGN_IN -> R.string.os_app_work_state_sign_in
    WaitReason.RETRY -> R.string.os_app_work_state_retry
    WaitReason.OTHER -> R.string.os_app_work_state_waiting
}

private fun failLabel(reason: FailReason): Int = when (reason) {
    FailReason.NO_CONNECTION -> R.string.os_app_work_fail_no_connection
    FailReason.SIGN_IN -> R.string.os_app_work_fail_sign_in
    FailReason.NO_SPACE -> R.string.os_app_work_fail_no_space
    FailReason.NOT_FOUND -> R.string.os_app_work_fail_not_found
    FailReason.REFUSED -> R.string.os_app_work_fail_refused
    FailReason.NO_FOLDER -> R.string.os_app_work_fail_no_folder
    FailReason.UNKNOWN -> R.string.os_app_work_fail_unknown
}
