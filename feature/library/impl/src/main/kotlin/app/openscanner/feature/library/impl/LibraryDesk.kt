// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.component.osHoverTint
import app.openscanner.core.designsystem.component.osPointer
import app.openscanner.core.designsystem.component.stackTilt
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.ui.OsContextItem
import app.openscanner.core.ui.OsContextMenu
import app.openscanner.core.ui.PageCover
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.onSecondaryClick
import app.openscanner.core.ui.statusLabelRes
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * The chips over the desk (Milestone R, R.5): the sort, then "All" and one chip per document type the library has, each with its
 * count. The selected chip is the quiet raised one the chip row draws; a tap on a type chip filters the library to that type.
 */
@Composable
internal fun DeskChipRow(
    sortLabel: String,
    onSort: () -> Unit,
    total: Int,
    counts: Map<DocumentType, Int>,
    selectedType: DocumentType?,
    onType: (DocumentType?) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "sort") {
            // The order, marked as one, so it does not read as another filter beside All and the types.
            OsChip(text = sortLabel, onClick = onSort, leading = OsIcons.Sort)
        }
        item(key = "all") {
            OsChip(
                text = stringResource(R.string.os_feature_library_impl_chip_all, total),
                selected = selectedType == null,
                onClick = { onType(null) },
            )
        }
        items(
            // An unknown type is no type: "Unsorted" is not a thing to filter by, so it never gets a chip.
            items = DocumentType.entries.filter { it != DocumentType.UNKNOWN && (counts[it] ?: 0) > 0 },
            key = { it.id },
        ) { type ->
            val label = stringResource(type.labelRes())
            OsChip(
                text = stringResource(R.string.os_feature_library_impl_chip_count, label, counts[type] ?: 0),
                selected = selectedType == type,
                onClick = { onType(type) },
            )
        }
    }
}

/**
 * The strip that shows the suggestions waiting for a look (Milestone N2 and R.5): "3 suggestions to review", a quiet row that opens
 * the inbox. It is shown only while some wait.
 */
@Composable
internal fun SuggestionStrip(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val text = pluralStringResource(R.plurals.os_feature_library_impl_suggestions_strip, count, count)
    val description = stringResource(R.string.os_feature_library_impl_suggestions_cd)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = OsIcons.ChevronRight,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * The month rail on the end edge (Milestone R, R.5): one glass tier with a button per month, and the month in view marked. A tap jumps
 * the grid to that month's heading. It is drawn only when the library spans two months or more.
 */
@Composable
internal fun MonthRail(
    months: List<YearMonth>,
    current: YearMonth?,
    onJump: (YearMonth) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    GlassSurface(state = glass, modifier = modifier.width(48.dp), shape = RoundedCornerShape(24.dp)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            months.forEach { month ->
                val short = remember(month) { OsDates.monthShort(month.atDay(1)) }
                val full = remember(month) { OsDates.monthYear(month.atDay(1)) }
                val description = stringResource(R.string.os_feature_library_impl_rail_jump, full)
                val isCurrent = month == current
                Box(
                    Modifier
                        .size(width = 48.dp, height = 48.dp)
                        .clickable(role = Role.Button, onClick = { onJump(month) })
                        .semantics {
                            contentDescription = description
                            selected = isCurrent
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = short,
                        color = if (isCurrent) OsTheme.colors.ink else OsTheme.colors.inkFaint,
                        style = AppType.metadata.copy(fontSize = 11.sp),
                    )
                }
            }
        }
    }
}

/**
 * One document on the desk (Milestone R, R.5): its pages as a leaning stack, the title, and up to two short lines under it. The lines
 * follow the desk's rules, in order:
 *
 * - the newest scan of the day, and an unfinished scan, wear a glass Continue on their stack and say when they were scanned
 *   (Continue on the newest stack is the owner's pick, ROADMAP R.5; D5-031 is answered by that);
 * - a title that more than one listed document shares dims, and the line under it says what differs ([differenceOf]);
 * - otherwise the first line of its text shows, unless the document is sensitive, which shows its source app and date instead;
 * - the pages and the time close the card, except for the newest scan, which says only when it was scanned.
 *
 * A long press chooses it, and a screen reader also gets Delete (and Add pages on the newest scan) as actions.
 */
@Composable
internal fun DeskCard(
    document: Document,
    today: LocalDate,
    zone: ZoneId,
    selected: Boolean,
    onClick: () -> Unit,
    onSelect: () -> Unit,
    onTrash: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /** How many listed documents share this title, or null when it is theirs alone. */
    sharedCount: Int? = null,
    /** True for the newest scan of the day: it wears the Continue button and says when it was scanned (ROADMAP R.5). */
    continueHere: Boolean = false,
    /** True for an unfinished scan: it wears Continue and can be discarded, and its title is "Unfinished scan". */
    unfinished: Boolean = false,
    onContinue: (() -> Unit)? = null,
    onAddPages: (() -> Unit)? = null,
    onDiscard: (() -> Unit)? = null,
    /** The documents chosen now, read when a drag starts, so a drag of the selection carries all of them. */
    selection: () -> List<DocumentId> = { emptyList() },
) {
    // The interaction source is hoisted so the press scale and the stack's fan read the *same* press.
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val trashLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete)
    val selectLabel = stringResource(R.string.os_feature_library_impl_select_action)
    val openLabel = stringResource(R.string.os_feature_library_impl_import_open)
    val addPagesLabel = stringResource(R.string.os_feature_library_impl_add_pages_action)
    val continueLabel = stringResource(R.string.os_feature_library_impl_continue_here)
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    val pages = pluralStringResource(R.plurals.os_feature_library_impl_pages, document.pageCount, document.pageCount)
    val stamp = deskStamp(document.updatedAt, today, zone)
    val sensitive = document.sensitive && !unfinished
    val shared = sharedCount != null && !unfinished
    val title = if (unfinished) stringResource(R.string.os_feature_library_impl_resume_title) else document.title
    // "Just scanned" only for a scan made today; an older scan opened again today says when it was last changed, with its day, so the
    // card's two times never disagree with "Just" (D3-028).
    val justScanned = when {
        !continueHere && !unfinished -> {
            null
        }

        // The time it was scanned, not the time it was last edited: an edit made later does not move the scan's time.
        madeToday(document.createdAt, today, zone) -> {
            stringResource(R.string.os_feature_library_impl_just_scanned, deskTime(document.createdAt, zone))
        }

        else -> {
            stringResource(R.string.os_feature_library_impl_changed_at, deskDayAndTime(document.updatedAt, zone))
        }
    }
    val differs: String? = when {
        !shared -> null
        else -> differenceOf(document) ?: deskDayAndTime(document.updatedAt, zone)
    }
    val firstLine: String? = if (shared || unfinished) null else visibleFirstLine(document)
    val sourceLine: String? = if (sensitive) {
        document.sourceApp?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.os_feature_library_impl_from_app, it) }
    } else {
        null
    }
    val sensitiveDay = if (sensitive) deskDayAndTime(document.updatedAt, zone) else null
    // The unfinished scan's time is on its first line ("Just scanned · 19:02"), so the pages line does not say it again (R.5 fix).
    val meta = when {
        unfinished -> pages
        continueHere -> null
        sensitive -> pages
        else -> stringResource(R.string.os_feature_library_impl_size_and_pages, pages, stamp)
    }
    // A card that is still being read, or failed, says so to a screen reader too: the visible line is not in its description otherwise.
    val processing: String? = if (unfinished) {
        null
    } else {
        when (document.processingState) {
            ProcessingState.QUEUED, ProcessingState.PROCESSING, ProcessingState.FAILED -> {
                stringResource(document.processingState.statusLabelRes())
            }

            else -> {
                null
            }
        }
    }
    val description = listOfNotNull(
        title,
        justScanned ?: differs ?: firstLine ?: sourceLine ?: sensitiveDay,
        meta,
        processing,
    ).joinToString(". ")

    Box(
        modifier
            .fillMaxWidth()
            .pressScale(interaction)
            .osHoverTint(hovered)
            .osPointer(interaction)
            .onSecondaryClick { menuAt = it }
            // Dragged out of the app (FR-UX-014): a mouse drag, or a touch drag on a selected card. A long press selects, as before.
            .libraryCardDrag(documentId = document.id, title = document.title, selected = selected, selection = selection)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = selectLabel,
                onLongClick = onSelect,
                onClick = onClick,
            )
            .semantics {
                this.selected = selected
                contentDescription = description
                customActions = buildList {
                    add(
                        CustomAccessibilityAction(trashLabel) {
                            onTrash()
                            true
                        },
                    )
                    onAddPages?.let { addPages ->
                        add(
                            CustomAccessibilityAction(addPagesLabel) {
                                addPages()
                                true
                            },
                        )
                    }
                }
            },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth()) {
                PaperStack(
                    pageCount = document.pageCount,
                    interaction = interaction,
                    // Living stacks: each leans its own way, fans when held, and wears its page count.
                    tilt = stackTilt(document.id.value),
                    count = document.pageCount,
                    coverModifier = Modifier.osSharedElement(SharedKeys.cover(document.id.value)),
                    modifier = Modifier
                        .fillMaxWidth(DESK_STACK_WIDTH)
                        .aspectRatio(DESK_STACK_ASPECT)
                        .align(Alignment.Center)
                        .padding(top = 6.dp, bottom = 6.dp)
                        .then(
                            if (selected) {
                                Modifier.border(2.5.dp, OsTheme.colors.ink, RoundedCornerShape(6.dp))
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    // The first page, from the thumbnail file the pipeline wrote; white paper shows until it exists.
                    PageThumbnail(
                        path = document.coverThumbPath,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = PageCover.Scale,
                        alignment = PageCover.Place,
                    )
                }
                if ((continueHere || unfinished) && onContinue != null) {
                    ContinuePill(
                        label = continueLabel,
                        onClick = onContinue,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                    )
                }
                if (unfinished && onDiscard != null) {
                    // The page under it is white in both themes, so the close control is drawn for white paper in both: a white disc and
                    // dark ink, not the theme's colours. The theme's ink is light in the dark theme and read as nothing on the page (D5-041,
                    // D6), and a card-coloured disc was drawn under the leaning page, so it did not help.
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(DISCARD_DISC),
                    ) {
                        OsIconButton(
                            icon = OsIcons.Close,
                            contentDescription = stringResource(R.string.os_feature_library_impl_cd_discard_draft),
                            onClick = onDiscard,
                            tint = DISCARD_INK,
                        )
                    }
                }
            }
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = title,
                    color = if (shared) OsTheme.colors.inkFaint else OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                when {
                    justScanned != null -> Text(
                        text = justScanned,
                        color = OsTheme.colors.inkMuted,
                        style = AppType.metadata.copy(fontSize = 12.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )

                    differs != null -> Text(
                        text = differs,
                        color = OsTheme.colors.ink,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )

                    firstLine != null -> Text(
                        text = firstLine,
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )

                    sourceLine != null || sensitiveDay != null -> Text(
                        text = listOfNotNull(sourceLine, sensitiveDay).joinToString(" · "),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                meta?.let {
                    Text(
                        text = it,
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (!unfinished) {
                    when (document.processingState) {
                        ProcessingState.QUEUED, ProcessingState.PROCESSING -> ReadingLine(
                            text = stringResource(document.processingState.statusLabelRes()),
                        )

                        ProcessingState.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(document.processingState.statusLabelRes()),
                                color = OsTheme.colors.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            // What failed is the text of some page or a render; the pipeline keeps whatever succeeded, so a
                            // retry starts where the last run stopped.
                            OsTextButton(
                                text = stringResource(R.string.os_feature_library_impl_retry_action),
                                onClick = onRetry,
                            )
                        }

                        else -> Unit
                    }
                }
            }
        }
        OsContextMenu(
            offset = menuAt,
            onDismiss = { menuAt = null },
            items = buildList {
                add(OsContextItem(label = openLabel, onClick = onClick))
                add(OsContextItem(label = selectLabel, onClick = onSelect))
                onAddPages?.let { add(OsContextItem(label = addPagesLabel, onClick = it)) }
                add(OsContextItem(label = trashLabel, onClick = onTrash))
            },
        )
    }
}

/** The glass Continue button on a stack: the newest scan's and an unfinished scan's, one tap from where the scan was left. */
@Composable
private fun ContinuePill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val glass = rememberGlassState()
    GlassSurface(state = glass, modifier = modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(50)) {
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label }
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            // At 200 % text the word was cut to "Continu" on a phone-width card (D3-021): it steps down to fit instead.
            val style = MaterialTheme.typography.labelLarge
            BasicText(
                text = label,
                style = style.copy(color = OsTheme.colors.ink),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = style.fontSize, stepSize = 1.sp),
            )
        }
    }
}

/** The board's "Reading text" line: a short bar and the label, while the pipeline works on a document. */
@Composable
internal fun ReadingLine(text: String) {
    Row(
        Modifier.padding(top = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(width = 56.dp, height = 3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(OsTheme.colors.outline),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.64f)
                    .background(OsTheme.colors.inkFaint),
            )
        }
        Text(text = text, color = OsTheme.colors.inkFaint, style = AppType.metadata.copy(fontSize = 11.5.sp))
    }
}

/**
 * The stamp a card's time takes (Milestone R, R.5): a clock time today, a weekday within the last week, a date before that. Resolved
 * per call, because the person can change the system language while the app runs.
 */
internal fun deskStamp(updatedAt: kotlin.time.Instant, today: LocalDate, zone: ZoneId): String {
    val time = Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(zone)
    val day = time.toLocalDate()
    return when {
        day == today -> OsDates.clock(time)
        day.isAfter(today.minusDays(WEEK_DAYS)) -> OsDates.weekday(day, short = true)
        else -> OsDates.dayMonth(time)
    }
}

/** Whether a document made at [createdAt] was made on [today]: only such a scan is "Just scanned" (D3-028). */
internal fun madeToday(createdAt: kotlin.time.Instant, today: LocalDate, zone: ZoneId): Boolean =
    Instant.ofEpochMilli(createdAt.toEpochMilliseconds()).atZone(zone).toLocalDate() == today

/** A clock time, as the "Just scanned" line writes it. */
internal fun deskTime(updatedAt: kotlin.time.Instant, zone: ZoneId): String =
    OsDates.clock(Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(zone))

/** A day and a clock time, for the line that tells a same-name document apart when it has no text or source of its own. */
internal fun deskDayAndTime(updatedAt: kotlin.time.Instant, zone: ZoneId): String =
    OsDates.dayMonthClock(Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(zone))

/** The month's heading as the bar and the rail write it: "October 2026". */
internal fun monthTitle(month: YearMonth): String = OsDates.monthYear(month.atDay(1))

/** The days back a card counts as "this week", and the weekday stamp it takes. */
private const val WEEK_DAYS = 7L

/** The stack's width as a share of its grid cell, and the proportion of a page (100 : 130, as the board draws it). */
private const val DESK_STACK_WIDTH = 0.92f
private const val DESK_STACK_ASPECT = 100f / 130f

/** The discard control's disc on an unfinished scan's white page, in either theme (D5-041). */
private val DISCARD_DISC = Color.White.copy(alpha = 0.92f)

/** The discard control's ink: the light theme's ink, which reads on white paper in either theme. */
private val DISCARD_INK = app.openscanner.core.designsystem.theme.InkOnWhitePaper
