// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.WorkbenchJob
import kotlin.math.min

/*
 * The parts every converter screen (R.14b) builds its workbench from: the job's words, the segmented choices, the sheet that opens
 * a choice of more than three, the desk card a file sits on, and the one-time hand-off of the file a screen was opened with.
 */

/** The share of a job that is done, from the pages it has made; 0 until the job reports its first page. */
internal fun progressFraction(done: Int, total: Int): Float =
    if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f

/**
 * "Page 3 of 12" for the page being made, from the pages done so far. Null before the job knows its total, so a job that cannot count
 * yet shows no count rather than a false one.
 */
@Composable
internal fun progressCount(done: Int, total: Int): String? =
    if (total > 0) osPageOf(min(done + 1, total), total) else null

/**
 * A conversion's phase as the workbench's job. The words come from the screen: each converter names its own work and result.
 *
 * Working reports its real count and offers [onStop] when the work can be stopped; Done says where the file went and offers [onNext];
 * Failed says why in plain words and offers [onTryAgain]. The original is never changed by a conversion, so the workbench says so.
 */
@Composable
internal fun convertJob(
    phase: ConvertPhase,
    workingTitle: String,
    doneTitle: String,
    doneWhere: String,
    fraction: Float,
    count: String?,
    nextLabel: String?,
    onNext: (() -> Unit)?,
    onTryAgain: () -> Unit,
    onStop: (() -> Unit)? = null,
): WorkbenchJob = when (phase) {
    ConvertPhase.Choosing, ConvertPhase.Cancelled -> WorkbenchJob.Ready

    ConvertPhase.Working -> WorkbenchJob.Working(title = workingTitle, fraction = fraction, count = count, onStop = onStop)

    ConvertPhase.Done -> WorkbenchJob.Done(
        title = doneTitle,
        whereItWent = doneWhere,
        nextStep = nextLabel,
        onNextStep = onNext,
    )

    is ConvertPhase.Failed -> WorkbenchJob.Failed(
        reason = stringResource(phase.failure.messageRes()),
        onTryAgain = onTryAgain,
    )
}

/**
 * Two or three answers as one segmented control. A disabled control keeps its look and ignores a tap, because the segmented control
 * takes no enabled flag of its own.
 */
@Composable
internal fun <T> ConvertChoices(
    choices: List<Pair<String, T>>,
    selected: T,
    enabled: Boolean,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    OsSegmentedControl(
        options = choices.map { it.second },
        selected = selected,
        onSelect = { if (enabled) onPick(it) },
        label = { value -> choices.firstOrNull { it.second == value }?.first.orEmpty() },
        modifier = modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f),
    )
}

/**
 * One row that opens a sheet of choices, for a choice with more than three answers. The row names the setting and shows the answer
 * it has now; the sheet lists every answer with a mark on the current one, and a pick closes it.
 */
@Composable
internal fun <T> ConvertChoiceRow(
    label: String,
    selectedLabel: String,
    choices: List<Pair<String, T>>,
    selected: T,
    enabled: Boolean,
    onPick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    OsListRow(
        title = label,
        subtitle = selectedLabel,
        leading = null,
        trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, tint = OsTheme.colors.inkFaint) },
        onClick = if (enabled) ({ open = true }) else null,
        modifier = Modifier.alpha(if (enabled) 1f else 0.5f),
    )
    if (open) {
        OsBottomSheet(onDismiss = { open = false }, title = label) {
            val mark = stringResource(R.string.os_feature_convert_impl_selected)
            choices.forEach { (text, value) ->
                val isSelected = value == selected
                val check: (@Composable () -> Unit)? = if (isSelected) {
                    { Icon(OsIcons.Check, contentDescription = mark, tint = OsTheme.colors.ink) }
                } else {
                    null
                }
                OsListRow(
                    title = text,
                    trailing = check,
                    onClick = {
                        onPick(value)
                        open = false
                    },
                )
            }
        }
    }
}

/** The card the file sits on: its name, one detail line under it, and a page icon, centred on the desk. */
@Composable
internal fun ConvertDeskPage(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Column(
        modifier
            .fillMaxSize()
            .padding(OsSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = OsIcons.Page,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(OsSpacing.xl * 2),
        )
        Text(
            text = title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = OsSpacing.sm),
        )
        if (detail != null) {
            Text(
                text = detail,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = OsSpacing.xxs),
            )
        }
    }
}

/**
 * Hands the screen the file it was opened with, once. [uri] is a picked file, or a document's PDF as the drag source gives it; the
 * screen's ViewModel copies it on the [onFile] call. Saved across rotation, so a rebuilt screen does not add the file twice.
 */
@Composable
internal fun OpenedWithFile(uri: Uri?, onFile: (Uri) -> Unit) {
    var handled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uri) {
        if (uri != null && !handled) {
            handled = true
            onFile(uri)
        }
    }
}
