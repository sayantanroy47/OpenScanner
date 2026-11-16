// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OsDoneCard
import app.openscanner.core.designsystem.component.OsFailureCard
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPageSheet
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsProgressCard
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PageRing
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/*
 * The workbench (the redesign's X2): the one scaffold every tool screen is built on, so a compress screen looks like it
 * belongs next to the camera.
 *
 *  ┌──────────────────────────────┐
 *  │ ←  Compress PDF               │  header: back on the start side, the title, one meta line
 *  │    Tenancy letter · 12 pages  │
 *  │                               │
 *  │        ┌──────────┐           │  the desk: the document on paper, large enough to read; the tool's
 *  │        │   page   │           │  live preview fills the page (before/after split, the composed page)
 *  │        └──────────┘           │
 *  │      ‹  Page 1 of 12  ›       │  an optional strip under the page (pager, picture strip)
 *  │╭─────────────────────────────╮│
 *  ││ 1.1 MB  from 4.2 MB      ˅  ││  the glass sheet: its heading (the predicted result), at most three
 *  ││ [Best|Balanced|Smallest]    ││  decisions, the Advanced row last, and ONE primary action at its foot
 *  ││ Advanced                  › ││
 *  ││ (   Compress to 1.1 MB    ) ││
 *  │╰─────────────────────────────╯│
 *  └──────────────────────────────┘
 *
 * The job's states play through the states kit: Ready shows the options and the primary action; Working replaces
 * them with a progress card with the real count, and rings the page in saffron; Done names where the file went and
 * the next step; Failed rings the page in red, says the original is unchanged, and offers Try again with the options
 * still there to change.
 *
 * List screens (Expenses, Warranties, Sending, Trash) use [OsWorkbenchListFrame]: the same header, job states and
 * pinned action, without the page.
 */

/** The state of the job a workbench runs. The tool's view model maps its own state to one of these. */
@Immutable
sealed interface WorkbenchJob {
    /** Nothing running: the options and the primary action show. */
    data object Ready : WorkbenchJob

    /**
     * Running, with a real number.
     *
     * @property title what it is doing, as a verb ("Making it smaller").
     * @property fraction 0 to 1, from the job.
     * @property count the count line ("Page 7 of 12"; `osPageOf`).
     * @property onStop stops the job, or null when it cannot be stopped.
     */
    data class Working(
        val title: String,
        val fraction: Float,
        val count: String? = null,
        val secondsLeft: Int? = null,
        val onStop: (() -> Unit)? = null,
    ) : WorkbenchJob

    /**
     * Finished.
     *
     * @property title the result ("Made smaller").
     * @property whereItWent names where the file went and what changed ("A copy in Tax 2026, 1.1 MB").
     * @property nextStep the obvious next step ("Share the smaller copy"), with [onNextStep].
     */
    data class Done(
        val title: String,
        val whereItWent: String,
        val nextStep: String? = null,
        val onNextStep: (() -> Unit)? = null,
        val onUndo: (() -> Unit)? = null,
    ) : WorkbenchJob

    /**
     * Failed. The reason is in plain words ("Page 7 could not be read."); the workbench adds "The original is
     * unchanged." when [originalUnchanged], which is true for every tool that writes a copy.
     */
    data class Failed(
        val reason: String,
        val onTryAgain: () -> Unit,
        val details: String? = null,
        val originalUnchanged: Boolean = true,
    ) : WorkbenchJob
}

/** Which part of the options sheet shows. */
enum class WorkbenchSheetValue {
    /** Only the heading and the primary action, so the page has the most room. */
    PEEK,

    /** The everyday decisions, the Advanced row and the primary action. Where a workbench opens. */
    OPTIONS,

    /** The Advanced controls in place of the everyday ones, with "Back to the usual choices". */
    ADVANCED,
}

/**
 * The options sheet's state, hoisted so a screen can open Advanced from elsewhere (a search hit) and so Back can
 * close Advanced first: call [handleBack] from the screen's back handler and stop when it returns true.
 */
@Stable
class WorkbenchSheetState(initial: WorkbenchSheetValue = WorkbenchSheetValue.OPTIONS) {
    var value: WorkbenchSheetValue by mutableStateOf(initial)

    fun showOptions() {
        value = WorkbenchSheetValue.OPTIONS
    }

    fun showAdvanced() {
        value = WorkbenchSheetValue.ADVANCED
    }

    fun peek() {
        value = WorkbenchSheetValue.PEEK
    }

    /** Leaves Advanced (or the peek) for the usual options; true when it did, so Back should go no further. */
    fun handleBack(): Boolean {
        if (value == WorkbenchSheetValue.OPTIONS) return false
        value = WorkbenchSheetValue.OPTIONS
        return true
    }

    companion object {
        val Saver: Saver<WorkbenchSheetState, String> = Saver(
            save = { it.value.name },
            restore = { name ->
                WorkbenchSheetState(
                    WorkbenchSheetValue.entries.firstOrNull { it.name == name }
                        ?: WorkbenchSheetValue.OPTIONS,
                )
            },
        )
    }
}

/** A [WorkbenchSheetState] that survives rotation and process death. */
@Composable
fun rememberWorkbenchSheetState(initial: WorkbenchSheetValue = WorkbenchSheetValue.OPTIONS): WorkbenchSheetState =
    rememberSaveable(saver = WorkbenchSheetState.Saver) { WorkbenchSheetState(initial) }

/**
 * The tool-screen scaffold (X2). See the diagram at the top of this file.
 *
 * @param title the tool's name ("Compress PDF"); [meta] the one line under it ("Tenancy letter · 12 pages").
 * @param onBack the back arrow on the start side; a workbench is a pushed screen.
 * @param page the live preview, drawn on the page lying on the desk ([OsPageSheet], [pageAspect] wide to high).
 *   Feed it the tool's render: [OsBeforeAfter] for a before/after split, the composed page for Images to PDF.
 * @param sheetHeading the predicted result, large ("1.1 MB"), with [sheetHeadingMeta] after it ("from 4.2 MB").
 * @param primaryLabel the ONE primary action, naming its result ("Compress to 1.1 MB", "Make PDF").
 * @param options at most three everyday decisions (`OsSegmentedControl`s, rows that open a sheet). The Advanced row
 *   follows them on its own when [advanced] is given; do not add one here.
 * @param advancedInside the plain names of what [advanced] holds, for the Advanced row's subtitle.
 * @param advanced the expert controls, shown in the same sheet in place of [options] ([AdvancedOptionRow]s).
 * @param belowPage an optional strip under the page ([OsPagePager], a picture strip for reordering).
 * @param actions icon buttons at the end of the header (at most two).
 * @param pageDescription what TalkBack says for the page ("Page 1 of Tenancy letter, compressed preview").
 */
@Composable
fun OsWorkbench(
    title: String,
    onBack: () -> Unit,
    primaryLabel: String,
    onPrimary: () -> Unit,
    page: @Composable BoxScope.() -> Unit,
    options: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    meta: String? = null,
    job: WorkbenchJob = WorkbenchJob.Ready,
    sheetState: WorkbenchSheetState = rememberWorkbenchSheetState(),
    sheetHeading: String? = null,
    sheetHeadingMeta: String? = null,
    primaryIcon: ImageVector? = null,
    primaryEnabled: Boolean = true,
    advancedInside: List<String> = emptyList(),
    advanced: (@Composable ColumnScope.() -> Unit)? = null,
    belowPage: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    pageAspect: Float = A4_ASPECT,
    pageDescription: String? = null,
) {
    val glass = rememberGlassState()
    // The keyboard lifts the whole bench (a password, a page range), so the field being typed in and the primary action stay above it.
    // The app draws edge to edge, so the window does not shrink for the keyboard on its own. The padding consumes the keyboard's
    // height, so the sheet's own navigation-bar padding below adds nothing while the keyboard is up (N1).
    BoxWithConstraints(modifier.fillMaxSize().imePadding()) {
        // The sheet never takes more than 60 % of the screen, so the page stays in view; past that its options scroll.
        val sheetMax = maxHeight * SHEET_MAX_FRACTION
        Column(Modifier.fillMaxSize()) {
            OsWorkbenchHeader(title = title, meta = meta, onBack = onBack, actions = actions)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .glassSource(glass)
                    .padding(horizontal = OsSpacing.xl, vertical = OsSpacing.sm),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(OsSpacing.sm)) {
                    OsPageSheet(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = PAGE_MAX_WIDTH)
                            .aspectRatio(pageAspect, matchHeightConstraintsFirst = true)
                            .then(
                                if (pageDescription != null) {
                                    Modifier.semantics { this.contentDescription = pageDescription }
                                } else {
                                    Modifier
                                },
                            ),
                        tilt = PAGE_TILT,
                        ring = when (job) {
                            is WorkbenchJob.Working -> PageRing.WORKING
                            is WorkbenchJob.Failed -> PageRing.FAILED
                            else -> PageRing.NONE
                        },
                        content = page,
                    )
                    if (belowPage != null) belowPage()
                }
            }
            GlassSurface(
                state = glass,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = OsTheme.shape.sheet, topEnd = OsTheme.shape.sheet),
            ) {
                WorkbenchSheet(
                    maxHeight = sheetMax,
                    state = sheetState,
                    job = job,
                    heading = sheetHeading,
                    headingMeta = sheetHeadingMeta,
                    options = options,
                    advancedInside = advancedInside,
                    advanced = advanced,
                    primaryLabel = primaryLabel,
                    primaryIcon = primaryIcon,
                    primaryEnabled = primaryEnabled,
                    onPrimary = onPrimary,
                )
            }
        }
    }
}

/**
 * The workbench without the page, for list screens (Expenses, Warranties, Sending, Trash): the same header and job
 * states, the list in [content] (it gets a modifier that fills the space between), and an optional single primary
 * action pinned at the foot on glass ("Read a receipt").
 */
@Composable
fun OsWorkbenchListFrame(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    meta: String? = null,
    job: WorkbenchJob = WorkbenchJob.Ready,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    primaryIcon: ImageVector? = null,
    primaryEnabled: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val glass = rememberGlassState()
    val pinnedPrimary = primaryLabel != null && onPrimary != null
    // The keyboard lifts the frame, so a field near the foot and the pinned action are never under it (N1).
    Column(modifier.fillMaxSize().imePadding()) {
        OsWorkbenchHeader(title = title, meta = meta, onBack = onBack, actions = actions)
        if (job !is WorkbenchJob.Ready) {
            Column(Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xs)) { JobState(job) }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // With no pinned action the list runs to the foot of the screen, so it stops above the system's navigation bar
                // itself: the last row of History, People, a kit or Trash sat under the back and home buttons (N1). With an
                // action, the glass bar below pads for the navigation bar instead.
                .then(if (pinnedPrimary) Modifier else Modifier.navigationBarsPadding())
                .glassSource(glass),
        ) { content(Modifier.fillMaxSize()) }
        if (primaryLabel != null && onPrimary != null) {
            GlassSurface(
                state = glass,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = OsTheme.shape.sheet, topEnd = OsTheme.shape.sheet),
            ) {
                OsPrimaryButton(
                    text = primaryLabel,
                    onClick = onPrimary,
                    icon = primaryIcon,
                    enabled = primaryEnabled && job !is WorkbenchJob.Working,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(OsSpacing.md),
                )
            }
        }
    }
}

/**
 * The header of a pushed tool screen: the same [PushedHeader] as every [OsScreen] (A13-011), at the workbench size, so the
 * [title] takes up to two lines in the small title cut, the [meta] line sits under it, and up to two [actions] end the line.
 * No X: an X belongs to sheets and dialogs only.
 */
@Composable
fun OsWorkbenchHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    meta: String? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    PushedHeader(
        title = title,
        onBack = onBack,
        titleStyle = MaterialTheme.typography.headlineSmall,
        titleLines = 2,
        subtitle = meta,
        subtitleStyle = AppType.metadata.tabular(),
        trailing = null,
        trailingRow = actions,
        modifier = modifier,
    )
}

/** The options sheet's content: heading, the state's part, the primary action at the foot. */
@Composable
private fun WorkbenchSheet(
    maxHeight: Dp,
    state: WorkbenchSheetState,
    job: WorkbenchJob,
    heading: String?,
    headingMeta: String?,
    options: @Composable ColumnScope.() -> Unit,
    advancedInside: List<String>,
    advanced: (@Composable ColumnScope.() -> Unit)?,
    primaryLabel: String,
    primaryIcon: ImageVector?,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
) {
    val value = state.value
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .navigationBarsPadding()
            .animateContentSize()
            .padding(start = OsSpacing.md, end = OsSpacing.md, top = OsSpacing.sm, bottom = OsSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
                if (heading != null) {
                    Text(
                        text = heading,
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.titleLarge.tabular(),
                    )
                }
                if (headingMeta != null) {
                    Text(
                        text = headingMeta,
                        color = OsTheme.colors.inkFaint,
                        style = AppType.metadata.tabular(),
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
            }
            if (job is WorkbenchJob.Ready) {
                val peeking = value == WorkbenchSheetValue.PEEK
                OsIconButton(
                    icon = if (peeking) OsIcons.ChevronUp else OsIcons.ChevronDown,
                    contentDescription = stringResource(
                        if (peeking) R.string.os_core_ui_workbench_show_options else R.string.os_core_ui_workbench_hide_options,
                    ),
                    onClick = { if (peeking) state.showOptions() else state.peek() },
                )
            }
        }
        when (job) {
            WorkbenchJob.Ready -> {
                if (value != WorkbenchSheetValue.PEEK) {
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
                    ) {
                        if (value == WorkbenchSheetValue.ADVANCED && advanced != null) {
                            advanced()
                            OsTextButton(
                                text = stringResource(R.string.os_core_ui_advanced_back_to_usual),
                                onClick = state::showOptions,
                            )
                        } else {
                            options()
                            if (advanced != null) AdvancedRow(inside = advancedInside, onClick = state::showAdvanced)
                        }
                    }
                }
                OsPrimaryButton(
                    text = primaryLabel,
                    onClick = onPrimary,
                    icon = primaryIcon,
                    enabled = primaryEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // A finished or failed job keeps the options under its card: the person can change something and run again, which
            // an edit also clears the card for, instead of having to leave the tool and come back.
            is WorkbenchJob.Failed, is WorkbenchJob.Done -> {
                JobState(job)
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
                ) { options() }
            }

            else -> {
                JobState(job)
            }
        }
    }
}

/** A job's Working, Done or Failed card, from the states kit. Ready draws nothing. */
@Composable
private fun JobState(job: WorkbenchJob) {
    when (job) {
        WorkbenchJob.Ready -> Unit

        is WorkbenchJob.Working -> OsProgressCard(
            title = job.title,
            fraction = job.fraction,
            count = job.count,
            secondsLeft = job.secondsLeft,
            onStop = job.onStop,
        )

        is WorkbenchJob.Done -> OsDoneCard(
            title = job.title,
            detail = job.whereItWent,
            nextStep = job.nextStep,
            onNextStep = job.onNextStep,
            onUndo = job.onUndo,
        )

        is WorkbenchJob.Failed -> Column(verticalArrangement = Arrangement.spacedBy(OsSpacing.xxs)) {
            OsFailureCard(reason = job.reason, onFix = job.onTryAgain, details = job.details)
            if (job.originalUnchanged) {
                Text(
                    text = stringResource(R.string.os_core_ui_job_original_unchanged),
                    color = OsTheme.colors.inkMuted,
                    style = AppType.metadata,
                    modifier = Modifier.padding(horizontal = OsSpacing.xxs),
                )
            }
        }
    }
}

/** The page's lean on the desk (the board's −1.2°): paper set down by hand. */
private const val PAGE_TILT = -1.2f

/** On a tablet the page stops growing at a comfortable reading width. */
private val PAGE_MAX_WIDTH = 420.dp

/** The most of the screen the options sheet takes. */
private const val SHEET_MAX_FRACTION = 0.6f
