// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.proactive.ActionKind
import app.openscanner.core.domain.proactive.DueKind
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.domain.proactive.EntityAction
import app.openscanner.core.domain.proactive.EntityActions
import app.openscanner.core.domain.proactive.EntityKind
import app.openscanner.core.domain.proactive.FoundEntity
import app.openscanner.core.domain.proactive.LinkKind
import app.openscanner.core.domain.proactive.RelatedReason
import app.openscanner.core.domain.proactive.ReminderPlan
import app.openscanner.core.domain.proactive.UserConfirmation
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberPendingDelete
import app.openscanner.feature.document.impl.DocumentViewModel
import app.openscanner.feature.document.impl.R
import app.openscanner.feature.document.impl.ShareFiles
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The most entities of the text listed at once; a long letter has hundreds of dates, and the first ones are the ones wanted. */
private const val MAX_ENTITIES = 12

/** The most documents a link can be picked from at once. */
private const val MAX_LINK_CHOICES = 20

/** A calendar file, as the share sheet is told it is (RFC 5545). */
private const val CALENDAR_MIME = "text/calendar"
private const val ICS_EXTENSION = "ics"

/**
 * The proactive section of the document's details sheet (M6 6.3): the dates to remind, the things in the text to act on, the page
 * checks, a possible duplicate, the documents "See also", and the linked documents.
 *
 * A host, so the sheet can place it: it finds the document's ViewModel and collects its state here, which means the analysis runs
 * only while the sheet is on screen.
 */
@Composable
internal fun ProactiveSectionHost(
    documentId: DocumentId,
    onOpenDocument: (DocumentId) -> Unit,
    onMessage: (String) -> Unit,
) {
    val viewModel = osAssistedViewModel<ProactiveViewModel>(
        key = "proactive-${documentId.value}",
        extras = documentId.asProactiveExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    ProactiveSection(
        state = state,
        onAction = viewModel::onAction,
        onOpenDocument = onOpenDocument,
        onMessage = onMessage,
    )
}

/**
 * The section's content. Every control is a tap. A reminder is asked for and then confirmed by a second tap, which is the only
 * place a [UserConfirmation] is made; a link, a dismissal and a take-back are a tap each; an intent to another app starts only from
 * its control, and the other app does the saving or the sending.
 */
@Composable
internal fun ProactiveSection(
    state: ProactiveUiState,
    onAction: (ProactiveAction) -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val locale = remember { Locale.getDefault() }
    val noApp = stringResource(R.string.os_feature_document_impl_proactive_no_app)
    val copied = stringResource(R.string.os_feature_document_impl_proactive_copied)
    val noticeText = when (state.notice) {
        ProactiveNotice.REMINDER_SET -> stringResource(R.string.os_feature_document_impl_proactive_notice_reminder_set)
        ProactiveNotice.REMINDER_TAKEN_BACK -> stringResource(R.string.os_feature_document_impl_proactive_notice_taken_back)
        ProactiveNotice.REMINDER_TOO_LATE -> stringResource(R.string.os_feature_document_impl_proactive_notice_too_late)
        ProactiveNotice.LINKED -> stringResource(R.string.os_feature_document_impl_proactive_notice_linked)
        null -> null
    }
    LaunchedEffect(state.notice) {
        noticeText?.let {
            onMessage(it)
            onAction(ProactiveAction.NoticeShown)
        }
    }

    // Starts another app for one control, and says so when none can take the intent.
    val start: (Intent) -> Unit = { intent ->
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            onMessage(noApp)
        }
    }

    val calendarDescription = stringResource(R.string.os_feature_document_impl_calendar_file_description)
    val calendarChooser = stringResource(R.string.os_feature_document_impl_calendar_file_chooser)
    // A due date as a calendar file, handed to the share sheet from its chip (FR-SND-017). Nothing is scheduled: the calendar app
    // saves the event only if the person does.
    val shareCalendar: (DueRecord, String) -> Unit = { due, title ->
        scope.launch {
            val text = ProactiveIntents.calendarFileText(due, title, calendarDescription, Instant.now())
            val fileName = ShareFiles.fileName(title, ICS_EXTENSION)
            start(ShareFiles.chooser(context, fileName, CALENDAR_MIME, text, calendarChooser))
        }
    }

    // A reminder is a notification, and from Android 13 a notification is shown only once the person has allowed them. The request
    // is made here, when a reminder is set (the confirm tap), the way the other runtime permissions of the app are asked for.
    val askForNotifications = rememberNotificationRequest()
    // "Not a date" and "Not an action" hide a line for good, so each offers an Undo that puts it back (the same undo the other
    // removals of the app use).
    val dismissal = rememberPendingDelete()
    val dismissedDate = stringResource(R.string.os_feature_document_impl_proactive_dismissed_date)
    val dismissedAction = stringResource(R.string.os_feature_document_impl_proactive_dismissed_action)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val unlinkedMessage = stringResource(R.string.os_feature_document_impl_proactive_notice_unlinked)
    // The Undo of an unlink is offered once per unlink: the serial is kept across a turn of the phone.
    var offeredUnlink by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(state.unlinked?.serial) {
        val unlink = state.unlinked ?: return@LaunchedEffect
        if (unlink.serial != offeredUnlink) {
            offeredUnlink = unlink.serial
            dismissal.offer(
                message = unlinkedMessage,
                undoLabel = undoLabel,
                onCommit = {},
                onUndo = { onAction(ProactiveAction.RestoreLinks(unlink.links)) },
            )
        }
    }
    val onActionAsking: (ProactiveAction) -> Unit = { action ->
        if (action is ProactiveAction.ConfirmReminder || action is ProactiveAction.ConfirmActionReminder) askForNotifications()
        onAction(action)
        when (action) {
            is ProactiveAction.DismissDue -> dismissal.offer(
                message = dismissedDate,
                undoLabel = undoLabel,
                onCommit = {},
                onUndo = { onAction(ProactiveAction.RestoreDue(action.due)) },
            )

            is ProactiveAction.DismissAction -> dismissal.offer(
                message = dismissedAction,
                undoLabel = undoLabel,
                onCommit = {},
                onUndo = { onAction(ProactiveAction.RestoreAction(action.action)) },
            )

            else -> Unit
        }
    }

    Column(modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        DueDatesBlock(
            state = state,
            zone = zone,
            locale = locale,
            onAction = onActionAsking,
            onStart = start,
            onShareCalendar = shareCalendar,
        )
        ActionsBlock(state = state, zone = zone, locale = locale, onAction = onActionAsking, onStart = start)
        EntitiesBlock(
            entities = state.entities,
            onStart = start,
            onCopy = { text ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OpenScanner", text)))
                    onMessage(copied)
                }
            },
        )
        PageWarningsBlock(state = state)
        DuplicatesBlock(state = state, onOpenDocument = onOpenDocument)
        RelatedBlock(state = state, onOpenDocument = onOpenDocument)
        TextReasonLine(state = state)
        LinksBlock(state = state, onAction = onAction, onOpenDocument = onOpenDocument)
    }
}

/**
 * Asks for the notification permission on Android 13 and later, when it has not been given. The answer is not waited for: the
 * reminder is set either way, and a refusal only means its notification is not shown.
 */
@Composable
private fun rememberNotificationRequest(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        // Before Android 13 notifications need no runtime permission, and the permission's name does not exist there.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

// ------------------------------------------------------------------ dates

@Composable
private fun DueDatesBlock(
    state: ProactiveUiState,
    zone: ZoneId,
    locale: Locale,
    onAction: (ProactiveAction) -> Unit,
    onStart: (Intent) -> Unit,
    onShareCalendar: (DueRecord, String) -> Unit,
) {
    if (state.dueDates.isEmpty()) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_dates_title))
    state.dueDates.forEach { due ->
        DueRow(
            due = due,
            zone = zone,
            locale = locale,
            onAction = onAction,
            onStart = onStart,
            onShareCalendar = onShareCalendar,
        )
        if (state.pendingReminder?.id == due.id) {
            ConfirmReminderRow(due = due, zone = zone, locale = locale, onAction = onAction)
        }
    }
}

@Composable
private fun DueRow(
    due: DueRecord,
    zone: ZoneId,
    locale: Locale,
    onAction: (ProactiveAction) -> Unit,
    onStart: (Intent) -> Unit,
    onShareCalendar: (DueRecord, String) -> Unit,
) {
    val kind = stringResource(due.kind.labelRes())
    val date = OsDates.date(due.date, locale)
    val eventTitle = stringResource(R.string.os_feature_document_impl_proactive_event_title, kind, due.literal)
    val taskChooser = stringResource(R.string.os_feature_document_impl_proactive_task_chooser)
    OsListRow(
        title = stringResource(R.string.os_feature_document_impl_proactive_date_line, kind, date),
        subtitle = stringResource(R.string.os_feature_document_impl_proactive_read_from, due.literal),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val reminderAt = due.reminderAt
        if (due.state == DueState.REMINDER_SET && reminderAt != null) {
            OsChip(
                text = stringResource(
                    R.string.os_feature_document_impl_proactive_reminder_set_for,
                    formatInstant(reminderAt, zone, locale),
                ),
                onClick = {},
                selected = true,
                enabled = false,
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_take_back),
                onClick = { onAction(ProactiveAction.TakeBackReminder(due, UserConfirmation.fromTap())) },
            )
        } else {
            val canRemind = ReminderPlan.fireAt(due.date, zone, System.currentTimeMillis()) != null
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_remind),
                onClick = { onAction(ProactiveAction.AskReminder(due)) },
                enabled = canRemind,
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_calendar),
                onClick = { onStart(ProactiveIntents.allDayEvent(eventTitle, due.date)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_calendar_file),
                onClick = { onShareCalendar(due, eventTitle) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_task),
                onClick = {
                    onStart(ProactiveIntents.taskShare(subject = eventTitle, text = eventTitle, chooserTitle = taskChooser))
                },
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_dismiss),
                onClick = { onAction(ProactiveAction.DismissDue(due)) },
            )
        }
    }
    // A reminder that cannot be set any more says why, under its greyed chip, instead of leaving the chip unexplained.
    if (due.state != DueState.REMINDER_SET && ReminderPlan.fireAt(due.date, zone, System.currentTimeMillis()) == null) {
        WarningLine(stringResource(R.string.os_feature_document_impl_proactive_notice_too_late))
    }
}

/** The question a reminder chip asks. The confirm button is the one place a [UserConfirmation] is made. */
@Composable
private fun ConfirmReminderRow(
    due: DueRecord,
    zone: ZoneId,
    locale: Locale,
    onAction: (ProactiveAction) -> Unit,
) {
    val fireAt = ReminderPlan.fireAt(due.date, zone, System.currentTimeMillis())
    if (fireAt == null) {
        WarningLine(stringResource(R.string.os_feature_document_impl_proactive_notice_too_late))
        return
    }
    WarningLine(stringResource(R.string.os_feature_document_impl_proactive_confirm_question, formatInstant(fireAt, zone, locale)))
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_document_impl_proactive_confirm),
            onClick = { onAction(ProactiveAction.ConfirmReminder(UserConfirmation.fromTap())) },
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_proactive_not_now),
            onClick = { onAction(ProactiveAction.CancelAskReminder) },
        )
    }
}

// ------------------------------------------------------------------ things to do

/**
 * The requests in the text that are not dates (FR-AI-011), each with the line it is on. Remind me asks first, as a date's does, and
 * the confirm button sets it for nine the next morning. Share as task hands the line to the share sheet; Not an action removes it.
 */
@Composable
private fun ActionsBlock(
    state: ProactiveUiState,
    zone: ZoneId,
    locale: Locale,
    onAction: (ProactiveAction) -> Unit,
    onStart: (Intent) -> Unit,
) {
    if (state.actions.isEmpty()) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_actions_title))
    val taskChooser = stringResource(R.string.os_feature_document_impl_proactive_task_chooser)
    state.actions.forEach { action ->
        val kind = stringResource(action.kind.labelRes())
        OsListRow(
            title = action.literal,
            subtitle = kind,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val reminderAt = action.reminderAt
            if (action.state == DueState.REMINDER_SET && reminderAt != null) {
                OsChip(
                    text = stringResource(
                        R.string.os_feature_document_impl_proactive_reminder_set_for,
                        formatInstant(reminderAt, zone, locale),
                    ),
                    onClick = {},
                    selected = true,
                    enabled = false,
                )
                OsChip(
                    text = stringResource(R.string.os_feature_document_impl_proactive_take_back),
                    onClick = { onAction(ProactiveAction.TakeBackActionReminder(action, UserConfirmation.fromTap())) },
                )
            } else {
                OsChip(
                    text = stringResource(R.string.os_feature_document_impl_proactive_remind),
                    onClick = { onAction(ProactiveAction.AskActionReminder(action)) },
                )
            }
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_task),
                onClick = { onStart(ProactiveIntents.taskShare(subject = kind, text = action.literal, chooserTitle = taskChooser)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_proactive_not_an_action),
                onClick = { onAction(ProactiveAction.DismissAction(action)) },
            )
        }
        if (state.pendingAction?.id == action.id) {
            val fireAt = ReminderPlan.tomorrowAt(System.currentTimeMillis(), zone)
            WarningLine(stringResource(R.string.os_feature_document_impl_proactive_confirm_question, formatInstant(fireAt, zone, locale)))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_document_impl_proactive_confirm),
                    onClick = { onAction(ProactiveAction.ConfirmActionReminder(UserConfirmation.fromTap())) },
                )
                OsTextButton(
                    text = stringResource(R.string.os_feature_document_impl_proactive_not_now),
                    onClick = { onAction(ProactiveAction.CancelAskActionReminder) },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ the text

@Composable
private fun EntitiesBlock(
    entities: List<FoundEntity>,
    onStart: (Intent) -> Unit,
    onCopy: (String) -> Unit,
) {
    // The first MAX_ENTITIES are listed at first; the rest are one tap away, so none of the text's dates or amounts is lost.
    var showAll by rememberSaveable { mutableStateOf(false) }
    if (entities.isEmpty()) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_text_title))
    val calendarTitle = stringResource(R.string.os_feature_document_impl_proactive_event_from_text)
    val shown = if (showAll) entities else entities.take(MAX_ENTITIES)
    shown.forEach { entity ->
        OsListRow(
            title = entity.text,
            subtitle = stringResource(entity.kind.labelRes()),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EntityActions.forEntity(entity).forEach { action ->
                OsChip(
                    text = stringResource(action.labelRes()),
                    onClick = {
                        if (action is EntityAction.Copy) {
                            onCopy(action.text)
                        } else {
                            ProactiveIntents.forEntityAction(action, calendarTitle)?.let(onStart)
                        }
                    },
                )
            }
        }
    }
    if (!showAll && entities.size > MAX_ENTITIES) {
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_proactive_show_all, entities.size),
            onClick = { showAll = true },
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

// ------------------------------------------------------------------ pages and duplicates

@Composable
private fun PageWarningsBlock(state: ProactiveUiState) {
    val pages = state.pageSet
    if (!pages.hasWarnings) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_pages_title))
    val total = pages.expectedTotal
    pages.missing.forEach { number ->
        WarningLine(
            if (total != null) {
                stringResource(R.string.os_feature_document_impl_proactive_page_missing, number, total)
            } else {
                stringResource(R.string.os_feature_document_impl_proactive_page_missing_unknown, number)
            },
        )
    }
    pages.duplicated.forEach { number ->
        WarningLine(stringResource(R.string.os_feature_document_impl_proactive_page_repeated, number))
    }
    pages.blankPages.forEach { index ->
        WarningLine(stringResource(R.string.os_feature_document_impl_proactive_page_blank, index + 1))
    }
}

/**
 * Why the section has nothing to show, when the text is the reason (A3-021): the pages were never read, or their text is out of date.
 * Drawn only when nothing was found, so a section with dates or links never says it.
 */
@Composable
private fun TextReasonLine(state: ProactiveUiState) {
    val nothingFound = state.dueDates.isEmpty() && state.actions.isEmpty() && state.entities.isEmpty() &&
        state.duplicates.isEmpty() && state.related.isEmpty()
    if (!nothingFound) return
    val reason = when {
        state.unreadPages > 0 -> stringResource(R.string.os_feature_document_impl_proactive_text_unread)
        state.stalePages > 0 -> stringResource(R.string.os_feature_document_impl_proactive_text_stale)
        else -> return
    }
    Text(
        text = reason,
        color = OsTheme.colors.inkFaint,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun WarningLine(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun DuplicatesBlock(state: ProactiveUiState, onOpenDocument: (DocumentId) -> Unit) {
    if (state.duplicates.isEmpty()) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_duplicates_title))
    state.duplicates.forEach { match ->
        OsListRow(
            title = state.titles[match.documentId].orEmpty(),
            subtitle = stringResource(R.string.os_feature_document_impl_proactive_duplicate_subtitle),
            modifier = Modifier.fillMaxWidth(),
            onClick = { onOpenDocument(match.documentId) },
        )
    }
}

// ------------------------------------------------------------------ see also and links

@Composable
private fun RelatedBlock(state: ProactiveUiState, onOpenDocument: (DocumentId) -> Unit) {
    if (state.related.isEmpty()) return
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_related_title))
    state.related.forEach { match ->
        val reasons = match.reasons.sortedBy { it.ordinal }.map { stringResource(it.labelRes()) }
        OsListRow(
            title = state.titles[match.documentId].orEmpty(),
            subtitle = reasons.joinToString(", "),
            modifier = Modifier.fillMaxWidth(),
            onClick = { onOpenDocument(match.documentId) },
        )
    }
}

@Composable
private fun LinksBlock(
    state: ProactiveUiState,
    onAction: (ProactiveAction) -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
) {
    OsSectionHeader(text = stringResource(R.string.os_feature_document_impl_proactive_links_title))
    val unlinkLabel = stringResource(R.string.os_feature_document_impl_proactive_unlink)
    state.chain.filter { it.depth > 0 }.forEach { step ->
        // Only a document linked to this one directly can be unlinked from here; one further along is unlinked from its own neighbour.
        val unlinkButton: @Composable () -> Unit = {
            OsTextButton(text = unlinkLabel, onClick = { onAction(ProactiveAction.Unlink(step.documentId)) })
        }
        OsListRow(
            title = state.titles[step.documentId].orEmpty(),
            subtitle = step.kind?.let { stringResource(it.labelRes()) },
            modifier = Modifier.fillMaxWidth(),
            onClick = { onOpenDocument(step.documentId) },
            trailing = if (step.depth == 1) unlinkButton else null,
        )
    }
    if (state.linking) {
        LinkPicker(state = state, onAction = onAction)
    } else {
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_proactive_link_button),
            onClick = { onAction(ProactiveAction.StartLinking) },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}

/**
 * The documents this one may be linked to, with the kind of link chosen first. Picking a document is the link. The first
 * [MAX_LINK_CHOICES] are listed; the rest are one tap away, so a document beyond the first twenty can still be linked.
 */
@Composable
private fun LinkPicker(state: ProactiveUiState, onAction: (ProactiveAction) -> Unit) {
    // Saved, so a turn of the phone keeps the kind the person chose and the full list they opened.
    var kind by rememberSaveable { mutableStateOf(LinkKind.RELATED) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    WarningLine(stringResource(R.string.os_feature_document_impl_proactive_link_as))
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinkKind.entries.forEach { option ->
            OsChip(
                text = stringResource(option.labelRes()),
                selected = option == kind,
                onClick = { kind = option },
            )
        }
    }
    val choices = if (showAll) state.linkChoices else state.linkChoices.take(MAX_LINK_CHOICES)
    choices.forEach { document ->
        OsListRow(
            title = document.title,
            modifier = Modifier.fillMaxWidth(),
            onClick = { onAction(ProactiveAction.Link(document.id, kind)) },
        )
    }
    if (!showAll && state.linkChoices.size > MAX_LINK_CHOICES) {
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_proactive_show_all, state.linkChoices.size),
            onClick = { showAll = true },
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
    OsTextButton(
        text = stringResource(R.string.os_feature_document_impl_proactive_link_cancel),
        onClick = { onAction(ProactiveAction.StopLinking) },
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

// ------------------------------------------------------------------ labels and formats

private fun ActionKind.labelRes(): Int = when (this) {
    ActionKind.SIGN -> R.string.os_feature_document_impl_proactive_action_kind_sign
    ActionKind.PAY -> R.string.os_feature_document_impl_proactive_action_kind_pay
    ActionKind.REPLY -> R.string.os_feature_document_impl_proactive_action_kind_reply
    ActionKind.RETURN -> R.string.os_feature_document_impl_proactive_action_kind_return
    ActionKind.BRING -> R.string.os_feature_document_impl_proactive_action_kind_bring
    ActionKind.CALL -> R.string.os_feature_document_impl_proactive_action_kind_call
    ActionKind.CONFIRM -> R.string.os_feature_document_impl_proactive_action_kind_confirm
}

private fun DueKind.labelRes(): Int = when (this) {
    DueKind.DUE -> R.string.os_feature_document_impl_proactive_kind_due
    DueKind.EXPIRY -> R.string.os_feature_document_impl_proactive_kind_expiry
    DueKind.APPOINTMENT -> R.string.os_feature_document_impl_proactive_kind_appointment
    DueKind.RENEWAL -> R.string.os_feature_document_impl_proactive_kind_renewal
}

private fun EntityKind.labelRes(): Int = when (this) {
    EntityKind.PHONE -> R.string.os_feature_document_impl_proactive_kind_phone
    EntityKind.EMAIL -> R.string.os_feature_document_impl_proactive_kind_email
    EntityKind.URL -> R.string.os_feature_document_impl_proactive_kind_url
    EntityKind.ADDRESS -> R.string.os_feature_document_impl_proactive_kind_address
    EntityKind.DATE -> R.string.os_feature_document_impl_proactive_kind_date
    EntityKind.AMOUNT -> R.string.os_feature_document_impl_proactive_kind_amount
}

private fun EntityAction.labelRes(): Int = when (this) {
    is EntityAction.Call -> R.string.os_feature_document_impl_proactive_action_call
    is EntityAction.SaveContact -> R.string.os_feature_document_impl_proactive_action_contact
    is EntityAction.Email -> R.string.os_feature_document_impl_proactive_action_email
    is EntityAction.Open -> R.string.os_feature_document_impl_proactive_action_open
    is EntityAction.ShowOnMap -> R.string.os_feature_document_impl_proactive_action_map
    is EntityAction.AddToCalendar -> R.string.os_feature_document_impl_proactive_calendar
    is EntityAction.Copy -> R.string.os_feature_document_impl_proactive_action_copy
}

private fun RelatedReason.labelRes(): Int = when (this) {
    RelatedReason.SHARED_REFERENCE -> R.string.os_feature_document_impl_proactive_reason_reference
    RelatedReason.SAME_ISSUER -> R.string.os_feature_document_impl_proactive_reason_issuer
    RelatedReason.SIMILAR_WORDS -> R.string.os_feature_document_impl_proactive_reason_words
}

private fun LinkKind.labelRes(): Int = when (this) {
    LinkKind.RELATED -> R.string.os_feature_document_impl_proactive_link_kind_related
    LinkKind.REPLY_TO -> R.string.os_feature_document_impl_proactive_link_kind_reply
    LinkKind.PAYMENT_FOR -> R.string.os_feature_document_impl_proactive_link_kind_payment
    LinkKind.WARRANTY_FOR -> R.string.os_feature_document_impl_proactive_link_kind_warranty
    LinkKind.SERVICE_FOR -> R.string.os_feature_document_impl_proactive_link_kind_service
    LinkKind.AMENDS -> R.string.os_feature_document_impl_proactive_link_kind_amends
}

/** A time on the phone's clock, in the app's own words for a day and a clock time, for example `17 Oct 2026, 09:00`. */
private fun formatInstant(epochMillis: Long, zone: ZoneId, locale: Locale): String {
    val time = OsDates.at(epochMillis, zone)
    return "${OsDates.date(time.toLocalDate(), locale)}, ${OsDates.clock(time, locale)}"
}

/** The extras that carry the document id to the proactive ViewModel, in the slot the document ViewModel reads too. */
private fun DocumentId.asProactiveExtras(): CreationExtras =
    MutableCreationExtras().apply { set(DocumentViewModel.DOCUMENT_ID, this@asProactiveExtras) }
