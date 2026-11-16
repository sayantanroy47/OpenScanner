// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.R
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import kotlin.math.ceil

/*
 * The states kit's cards (P1): what a screen shows while a job works, when it is done and when it failed. The rule they
 * carry: **every job shows a real number while it works, names the result and the next step when it is done, and says
 * why in plain words when it fails, with the fix first.** No spinner without a count, no "Working on it", no failure
 * whose only way out is Back.
 *
 * Each card is a polite live region (a failure an assertive one), so TalkBack reads the change without the person
 * having to find it.
 */

/**
 * "Page 3 of 12": the count every page job shows. A whole string resource with two numbers, never built from
 * pieces, so a translation can reorder it.
 */
@Composable
fun osPageOf(page: Int, total: Int): String = stringResource(R.string.os_core_designsystem_progress_page_of, page, total)

/**
 * A job at work (the board's "Reading text, Page 3 of 12"): an optional [icon] and the [title] (what it is doing, as a
 * verb: "Reading text", "Making it smaller"), the [count] at the end of the line ("Page 3 of 12", see [osPageOf]),
 * a determinate bar at [fraction], and under it the time left (from [secondsLeft], rounded, "About 40 seconds
 * left.") and, when [canLeave], "You can leave this screen." Stop sits at the end when [onStop] is given.
 *
 * @param fraction 0 to 1. Always a real fraction from the job: the kit has no indeterminate state, because a job
 *   that cannot count yet is "Ready" or "Queued", not working.
 * @param secondsLeft the job's estimate, or null when it has none yet (the line is then left out, never guessed).
 */
@Composable
fun OsProgressCard(
    title: String,
    fraction: Float,
    modifier: Modifier = Modifier,
    count: String? = null,
    icon: ImageVector? = null,
    secondsLeft: Int? = null,
    canLeave: Boolean = true,
    onStop: (() -> Unit)? = null,
) {
    val colors = OsTheme.colors
    val clamped = fraction.coerceIn(0f, 1f)
    StateCard(modifier = modifier, live = LiveRegionMode.Polite) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
            if (icon != null) OsIcon(icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp))
            Text(
                text = title,
                color = colors.ink,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (count != null) {
                Text(text = count, color = colors.inkFaint, style = AppType.metadata.tabular())
            }
        }
        OsProgressBar(fraction = clamped)
        val timeLeft = secondsLeft?.let(::timeLeftOf)
        if (timeLeft != null || canLeave || onStop != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (timeLeft != null) {
                        Text(text = timeLeftText(timeLeft), color = colors.inkFaint, style = AppType.metadata.tabular())
                    }
                    if (canLeave) {
                        Text(
                            text = stringResource(R.string.os_core_designsystem_progress_leave_ok),
                            color = colors.inkFaint,
                            style = AppType.metadata,
                        )
                    }
                }
                if (onStop != null) {
                    OsTextButton(text = stringResource(R.string.os_core_designsystem_progress_stop), onClick = onStop)
                }
            }
        }
    }
}

/**
 * The determinate bar on its own (the board's `.prog`): 6 dp, saffron on a field track. It moves smoothly between
 * the job's reports and jumps straight to them under reduce motion. TalkBack reads it as a progress bar.
 */
@Composable
fun OsProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val motion = OsTheme.motion
    val target = fraction.coerceIn(0f, 1f)
    val shown = if (motion.animationsEnabled) {
        val animated by animateFloatAsState(target, animationSpec = motion.settle, label = "osProgressBar")
        animated
    } else {
        target
    }
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(shape)
            .background(OsTheme.colors.field)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) },
    ) {
        Box(
            Modifier
                .fillMaxWidth(shown)
                .height(6.dp)
                .clip(shape)
                .background(OsTheme.colors.accentFill),
        )
    }
}

/**
 * A job that finished (the board's "Made smaller, 4.2 to 1.1 MB" with "Share the smaller copy" and Undo): a check, the
 * [title] naming the result, an optional [detail] ("4.2 to 1.1 MB", or where the file went: "In Downloads"), then the
 * obvious [nextStep] as a button and Undo when [onUndo] is given. [thumbnail] puts the result's page at the start.
 */
@Composable
fun OsDoneCard(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    nextStep: String? = null,
    onNextStep: (() -> Unit)? = null,
    onUndo: (() -> Unit)? = null,
    thumbnail: (@Composable () -> Unit)? = null,
) {
    val colors = OsTheme.colors
    StateCard(modifier = modifier, live = LiveRegionMode.Polite) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
            if (thumbnail != null) thumbnail()
            OsIcon(OsIcons.Check, contentDescription = null, tint = colors.success, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(text = title, color = colors.ink, style = MaterialTheme.typography.titleSmall)
                if (detail != null) {
                    Text(text = detail, color = colors.inkFaint, style = AppType.metadata.tabular())
                }
            }
        }
        if ((nextStep != null && onNextStep != null) || onUndo != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
                if (nextStep != null && onNextStep != null) {
                    // It takes what the Undo button leaves, and wraps its words: at 200 % text the two side by side ran past the card's edge.
                    OsSecondaryButton(
                        text = nextStep,
                        onClick = onNextStep,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (onUndo != null) {
                    OsTextButton(text = stringResource(R.string.os_core_designsystem_done_undo), onClick = onUndo)
                }
            }
        }
    }
}

/**
 * A failure that takes a screen or a whole area (the board's viewer: "This PDF is locked"): an optional [art] (the
 * page that broke, a paper-cut picture), the [title] in plain words, the [reason] ("It was saved with a password.
 * Enter it to see the pages. The file stays as it is."), then **the fix first** as the primary button, another way out
 * as the secondary one, and "Show details" for the technical text, which is never the headline.
 *
 * @param fixLabel the fix ("Enter password", "Try again"); see [OsFailureCard] for a failure inside a screen.
 * @param details the technical text ("Encrypted, AES 256"), behind "Show details"; null leaves the toggle out.
 */
@Composable
fun OsFailure(
    title: String,
    reason: String,
    fixLabel: String,
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
    otherWayLabel: String? = null,
    onOtherWay: (() -> Unit)? = null,
    details: String? = null,
    art: (@Composable () -> Unit)? = null,
) {
    val colors = OsTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = OsSpacing.xl, vertical = OsSpacing.xl)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
    ) {
        if (art != null) {
            art()
            Box(Modifier.height(OsSpacing.xs))
        }
        Text(
            text = title,
            color = colors.ink,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(text = reason, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Box(Modifier.height(OsSpacing.xs))
        OsPrimaryButton(text = fixLabel, onClick = onFix, modifier = Modifier.fillMaxWidth())
        if (otherWayLabel != null && onOtherWay != null) {
            OsSecondaryButton(text = otherWayLabel, onClick = onOtherWay, modifier = Modifier.fillMaxWidth())
        }
        if (details != null) FailureDetails(details)
    }
}

/**
 * A failure inside a screen (the workbench's "Page 7 could not be read. The original is unchanged."): the [reason] in
 * the error colour, an optional [thumbnail] of the page that broke, the fix as a full-width button, an optional other
 * way out, and "Show details" when there is technical text.
 *
 * @param fixLabel defaults to "Try again", the commonest fix.
 */
@Composable
fun OsFailureCard(
    reason: String,
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
    fixLabel: String = stringResource(R.string.os_core_designsystem_failure_try_again),
    otherWayLabel: String? = null,
    onOtherWay: (() -> Unit)? = null,
    details: String? = null,
    thumbnail: (@Composable () -> Unit)? = null,
) {
    val colors = OsTheme.colors
    StateCard(modifier = modifier, live = LiveRegionMode.Assertive) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
            if (thumbnail != null) {
                thumbnail()
            } else {
                OsIcon(OsIcons.Warning, contentDescription = null, tint = colors.error, modifier = Modifier.size(20.dp))
            }
            Text(text = reason, color = colors.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
        OsSecondaryButton(text = fixLabel, onClick = onFix, modifier = Modifier.fillMaxWidth())
        if (otherWayLabel != null && onOtherWay != null) {
            OsTextButton(text = otherWayLabel, onClick = onOtherWay, modifier = Modifier.fillMaxWidth())
        }
        if (details != null) FailureDetails(details)
    }
}

/** "Show details" and the technical text it opens, in the fixed-width face, selectable by eye rather than by tap. */
@Composable
private fun FailureDetails(details: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    // The details open by growing their box, which is motion: under reduce motion they open at once.
    val animate = OsTheme.motion.animationsEnabled
    Column(
        Modifier.fillMaxWidth().then(if (animate) Modifier.animateContentSize() else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OsTextButton(
            text = stringResource(
                if (open) R.string.os_core_designsystem_failure_hide_details else R.string.os_core_designsystem_failure_show_details,
            ),
            onClick = { open = !open },
        )
        if (open) {
            Text(
                text = details,
                color = OsTheme.colors.inkMuted,
                style = AppType.mono,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                    .background(OsTheme.colors.field)
                    .padding(OsSpacing.sm),
            )
        }
    }
}

/** The card every state sits on (the board's `.card.state`): a card wash, a hairline, the row radius, 12 dp inside. */
@Composable
private fun StateCard(
    modifier: Modifier,
    live: LiveRegionMode,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(OsTheme.shape.row)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .semantics(mergeDescendants = false) { liveRegion = live }
            .padding(OsSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
    ) { content() }
}

/** How long a job has left, rounded the way a person says it. See [timeLeftOf]. */
sealed interface TimeLeft {
    /** Under a minute: whole seconds, rounded up to a multiple of 5 ("About 40 seconds"). */
    data class Seconds(val value: Int) : TimeLeft

    /** A minute or more: whole minutes, rounded up ("About 3 minutes"). */
    data class Minutes(val value: Int) : TimeLeft
}

/**
 * Rounds a job's estimate for people: nothing for 0 or less, seconds in steps of 5 up to 55, then whole minutes
 * rounded up (56 seconds is "About 1 minute"). Pure, so the rounding is tested on the JVM.
 */
fun timeLeftOf(seconds: Int): TimeLeft? = when {
    seconds <= 0 -> null
    seconds <= SECONDS_LIMIT -> TimeLeft.Seconds(((seconds + SECONDS_STEP - 1) / SECONDS_STEP) * SECONDS_STEP)
    else -> TimeLeft.Minutes(ceil(seconds / 60.0).toInt())
}

/** "About 40 seconds left." / "About 3 minutes left.", as whole plural resources. */
@Composable
fun timeLeftText(timeLeft: TimeLeft): String = when (timeLeft) {
    is TimeLeft.Seconds -> pluralStringResource(
        R.plurals.os_core_designsystem_progress_seconds_left,
        timeLeft.value,
        timeLeft.value,
    )

    is TimeLeft.Minutes -> pluralStringResource(
        R.plurals.os_core_designsystem_progress_minutes_left,
        timeLeft.value,
        timeLeft.value,
    )
}

/** Seconds are shown up to 55; past that the estimate is a minute. */
private const val SECONDS_LIMIT = 55

/** Seconds round up to a multiple of 5: an estimate that ticks every second reads as a countdown, not an estimate. */
private const val SECONDS_STEP = 5
