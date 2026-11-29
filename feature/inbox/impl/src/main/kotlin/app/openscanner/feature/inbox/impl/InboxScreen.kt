// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.suggest.AiChange
import app.openscanner.core.domain.suggest.ChangeSource
import app.openscanner.core.domain.suggest.Choice
import app.openscanner.core.domain.suggest.Evidence
import app.openscanner.core.domain.suggest.Reason
import app.openscanner.core.domain.suggest.Suggestion
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionPicker
import app.openscanner.core.model.DocumentType
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A page's picture on disk: the file to crop from, and the size the recognised boxes are fractions of. */
data class PageImage(
    val path: String,
    val width: Int,
    val height: Int,
)

/**
 * The review inbox (M6 6.1). [pageImage] finds the file a page's source crop is cut from; the screen itself is stateless over
 * [InboxState] so the screenshot lane can draw any state.
 */
@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    pageImage: suspend (String) -> PageImage?,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The line under the title is drawn in the body, not in the header: the header's back arrow is centred on the title and its line
    // together, so with a line under it the arrow sat beside the line instead of the title (Milestone R, R.4 fix).
    OsScreen(
        title = title,
        modifier = modifier,
        trailing = null,
        // Suggestions is opened from Tools, the Library's strip and Settings, so it needs a way back (Milestone R, N2, critique P2).
        onBack = onBack,
    ) { contentModifier ->
        InboxContent(
            state = state,
            onAction = viewModel::onAction,
            pageImage = pageImage,
            modifier = contentModifier,
            subtitle = subtitle,
        )
    }
}

/** The inbox as drawn, over one [InboxState]. [subtitle] is the line under the title, drawn first in the body. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InboxContent(
    state: InboxState,
    onAction: (InboxAction) -> Unit,
    pageImage: suspend (String) -> PageImage?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val undoHost = LocalUndoHost.current
    val acceptedText = stringResource(R.string.os_feature_inbox_impl_taken_accepted)
    val rejectedText = stringResource(R.string.os_feature_inbox_impl_taken_rejected)
    val undoText = stringResource(R.string.os_feature_inbox_impl_action_undo)
    // An accept or a reject is offered with Undo on a snackbar (A9e-019); the offer is shown once, and closing it ends the offer.
    // The offer already on screen. A rotation restarts this effect with the same offer, which must not be offered again: its Undo would
    // act on a change already taken back. Cleared once the offer is gone, so the next accept or reject is offered.
    var shownOffer by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.taken) {
        val offer = state.taken
        if (offer == null) {
            shownOffer = null
            return@LaunchedEffect
        }
        val key = "${offer.suggestionId}|${offer.changeId}|${offer.rejected}"
        if (key == shownOffer) return@LaunchedEffect
        shownOffer = key
        undoHost?.offerUndo(
            message = if (offer.rejected) rejectedText else acceptedText,
            undoLabel = undoText,
            onClosed = { onAction(InboxAction.TakenClosed(offer)) },
        ) { onAction(InboxAction.UndoTaken(offer)) }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            InboxTab.entries.forEach { tab ->
                OsChip(
                    text = stringResource(tabLabel(tab)),
                    selected = state.tab == tab,
                    onClick = { onAction(InboxAction.SelectTab(tab)) },
                )
            }
        }
        // While the Undo snackbar is up, it says an accept or a reject, so the inline line for those two waits (A9e-019).
        state.notice?.takeUnless { state.taken != null && (it == InboxNotice.ACCEPTED || it == InboxNotice.REJECTED) }?.let { notice ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(noticeText(notice)),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    // Takes the room the button does not need, so at 200 % font the text wraps instead of pushing the button off the edge.
                    modifier = Modifier.weight(1f),
                )
                OsTextButton(
                    text = stringResource(R.string.os_feature_inbox_impl_notice_dismiss),
                    onClick = { onAction(InboxAction.DismissNotice) },
                )
            }
        }
        when (state.tab) {
            InboxTab.REVIEW -> ReviewList(state, onAction, pageImage)
            InboxTab.HISTORY -> HistoryList(state.history, state.names, onAction)
            InboxTab.PEOPLE -> PeopleList(state, onAction)
            InboxTab.FIELDS -> FieldsEditor(state, onAction)
        }
    }
}

@Composable
private fun ReviewList(
    state: InboxState,
    onAction: (InboxAction) -> Unit,
    pageImage: suspend (String) -> PageImage?,
) {
    if (state.pending.isEmpty()) {
        OsEmptyState(
            title = stringResource(app.openscanner.feature.inbox.impl.R.string.os_feature_inbox_impl_review_empty_title),
            message = stringResource(app.openscanner.feature.inbox.impl.R.string.os_feature_inbox_impl_review_empty_message),
        )
        return
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        items(state.pending, key = { it.id }) { suggestion ->
            SuggestionCard(
                suggestion = suggestion,
                editing = state.editing?.id == suggestion.id,
                alternatives = state.alternatives[suggestion.id].orEmpty(),
                pickerOpen = state.pickerFor == suggestion.id,
                pickerOptions = state.pickerOptions,
                onAction = onAction,
                pageImage = pageImage,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionCard(
    suggestion: Suggestion,
    editing: Boolean,
    alternatives: List<Choice>,
    pickerOpen: Boolean,
    pickerOptions: List<Choice>,
    onAction: (InboxAction) -> Unit,
    pageImage: suspend (String) -> PageImage?,
) {
    // Kept across a rotation, so a half-typed correction is not lost. Each time editing starts (a new key) it begins from the suggestion's
    // value, so a correction that was cancelled is not the one Save writes next time.
    var draft by rememberSaveable(suggestion.id, editing) { mutableStateOf(suggestion.value) }
    // A rule match is always 50 %, and it is held because the rule was not sure: "Likely" would contradict that, so none is shown.
    val isRule = suggestion.kind == SuggestionKinds.RULE
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        // The kind, value, confidence and reason are read as one item by TalkBack; the buttons below stay separate.
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(
                text = stringResource(kindLabel(suggestion.kind)),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = displayValue(suggestion.kind, suggestion.value),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (!isRule) {
                Text(
                    text = stringResource(confidenceLabelRes(suggestion.confidence)),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Text(
                text = reasonText(suggestion.reason),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        suggestion.evidence?.let { evidence -> SourceCrop(evidence, pageImage) }
        if (editing) {
            Text(
                text = stringResource(R.string.os_feature_inbox_impl_edit_title),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 8.dp),
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_inbox_impl_edit_value)) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            // A FlowRow, not a Row: at 200 % font the buttons wrap to a second line instead of running off the card.
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_inbox_impl_action_save),
                    onClick = { onAction(InboxAction.AcceptEdited(suggestion.id, draft)) },
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_inbox_impl_action_cancel),
                    onClick = { onAction(InboxAction.StartEdit(null)) },
                )
            }
        } else {
            // A rule match is applied or dismissed, not accepted or rejected: its actions run in the rules engine.
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsPrimaryButton(
                    text = stringResource(
                        if (isRule) R.string.os_feature_inbox_impl_action_apply else R.string.os_feature_inbox_impl_action_accept,
                    ),
                    onClick = { onAction(InboxAction.Accept(suggestion.id)) },
                )
                if (InboxRules.editable(suggestion.kind)) {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_inbox_impl_action_edit),
                        onClick = { onAction(InboxAction.StartEdit(suggestion.id)) },
                    )
                }
                OsTextButton(
                    text = stringResource(
                        if (isRule) R.string.os_feature_inbox_impl_action_dismiss else R.string.os_feature_inbox_impl_action_reject,
                    ),
                    onClick = { onAction(InboxAction.Reject(suggestion.id)) },
                )
            }
            if (suggestion.kind in SuggestionPicker.KINDS) {
                PickerRow(suggestion, alternatives, pickerOpen, pickerOptions, onAction)
            }
        }
        OsDivider()
    }
}

/**
 * The learned alternatives to a folder, tag or type suggestion, each a chip that files the document under it, and "choose another",
 * which lists every folder, tag or type in the library.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerRow(
    suggestion: Suggestion,
    alternatives: List<Choice>,
    pickerOpen: Boolean,
    pickerOptions: List<Choice>,
    onAction: (InboxAction) -> Unit,
) {
    if (!pickerOpen) {
        if (alternatives.isNotEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_inbox_impl_alternatives),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 8.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                alternatives.forEach { choice ->
                    OsChip(
                        text = displayValue(suggestion.kind, choice.label),
                        onClick = { onAction(InboxAction.AcceptChoice(suggestion.id, choice)) },
                    )
                }
            }
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_inbox_impl_choose_another),
            onClick = { onAction(InboxAction.OpenPicker(suggestion.id, suggestion.kind)) },
        )
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pickerOptions.forEach { choice ->
                OsChip(
                    text = displayValue(suggestion.kind, choice.label),
                    onClick = { onAction(InboxAction.AcceptChoice(suggestion.id, choice)) },
                )
            }
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_inbox_impl_action_cancel),
            onClick = { onAction(InboxAction.ClosePicker) },
        )
    }
}

/** The part of the page the value was read from, cut from the page's picture. Nothing is drawn while it loads or when it cannot be cut. */
@Composable
private fun SourceCrop(evidence: Evidence, pageImage: suspend (String) -> PageImage?) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, evidence) {
        value = pageImage(evidence.pageId)?.let { page -> cropPage(page, evidence.box) }
    }
    bitmap?.let { image ->
        Image(
            bitmap = image,
            contentDescription = stringResource(R.string.os_feature_inbox_impl_crop_description),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().height(96.dp).padding(top = 8.dp),
        )
    }
}

/**
 * Decodes only the region [box] covers, so a large page is never loaded whole for one line of it. The crop is drawn at 96 dp, so the
 * region is sampled down to a size that still covers that (library-organise #28): a full-resolution decode of a large box costs memory
 * the drawing never shows.
 */
private suspend fun cropPage(page: PageImage, box: PageBox): ImageBitmap? = withContext(Dispatchers.IO) {
    if (page.width <= 0 || page.height <= 0) return@withContext null
    runCatching {
        // The one-argument form is API 31; before it, the two-argument form (its second argument is ignored) is the only one.
        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(page.path)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(page.path, false)
        } ?: return@runCatching null
        try {
            val left = (box.left * page.width).toInt().coerceIn(0, page.width - 1)
            val top = (box.top * page.height).toInt().coerceIn(0, page.height - 1)
            val right = (box.right * page.width).toInt().coerceIn(left + 1, page.width)
            val bottom = (box.bottom * page.height).toInt().coerceIn(top + 1, page.height)
            val longest = maxOf(right - left, bottom - top)
            val options = BitmapFactory.Options().apply { inSampleSize = (longest / CROP_MAX_PX).coerceAtLeast(1) }
            decoder.decodeRegion(Rect(left, top, right, bottom), options)?.asImageBitmap()
        } finally {
            decoder.recycle()
        }
    }.getOrNull()
}

/** The longest side, in pixels, a source crop is decoded to: well above what a 96 dp strip shows on any screen. */
private const val CROP_MAX_PX = 1024

@Composable
private fun HistoryList(history: List<AiChange>, names: Map<String, String>, onAction: (InboxAction) -> Unit) {
    if (history.isEmpty()) {
        OsEmptyState(
            title = stringResource(R.string.os_feature_inbox_impl_history_empty_title),
            message = stringResource(R.string.os_feature_inbox_impl_history_empty_message),
        )
        return
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        items(history, key = { it.id }) { change ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(
                    text = stringResource(kindLabel(change.kind)),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = if (change.oldValue.isEmpty()) {
                        stringResource(R.string.os_feature_inbox_impl_history_change_empty)
                    } else {
                        stringResource(
                            R.string.os_feature_inbox_impl_history_change,
                            historyValue(change.kind, change.oldValue, names),
                            historyValue(change.kind, change.newValue, names),
                        )
                    },
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(
                        when (change.source) {
                            ChangeSource.AUTO -> R.string.os_feature_inbox_impl_history_auto
                            ChangeSource.ACCEPTED -> R.string.os_feature_inbox_impl_history_accepted
                            ChangeSource.PERSON -> R.string.os_feature_inbox_impl_history_person
                        },
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.labelMedium,
                )
                if (change.isUndone) {
                    Text(
                        text = stringResource(R.string.os_feature_inbox_impl_history_undone),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.labelMedium,
                    )
                } else {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_inbox_impl_action_undo),
                        onClick = { onAction(InboxAction.Undo(change.id)) },
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            OsDivider()
        }
    }
}

@Composable
private fun PeopleList(state: InboxState, onAction: (InboxAction) -> Unit) {
    if (state.correspondents.isEmpty()) {
        OsEmptyState(
            title = stringResource(R.string.os_feature_inbox_impl_people_empty_title),
            message = stringResource(R.string.os_feature_inbox_impl_people_empty_message),
        )
        return
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        items(state.correspondents, key = { it.id }) { person ->
            val open = state.openCorrespondent == person.id
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(text = person.name, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = pluralStringResource(R.plurals.os_feature_inbox_impl_people_count, person.documentCount, person.documentCount),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.labelMedium,
                )
                OsTextButton(
                    text = stringResource(
                        if (open) R.string.os_feature_inbox_impl_people_hide else R.string.os_feature_inbox_impl_people_show,
                    ),
                    onClick = { onAction(InboxAction.OpenCorrespondent(person.id)) },
                )
                if (open) {
                    if (state.openDocuments.isEmpty()) {
                        Text(
                            text = stringResource(R.string.os_feature_inbox_impl_people_no_documents),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    state.openDocuments.forEach { document ->
                        Text(
                            text = document.title,
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                        )
                    }
                }
            }
            OsDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldsEditor(state: InboxState, onAction: (InboxAction) -> Unit) {
    // Kept across a rotation as well: a name the inbox refuses stays in the box, as the comment below says, and the kind is saved by name.
    var name by rememberSaveable(state.docType) { mutableStateOf("") }
    var kindName by rememberSaveable(state.docType) { mutableStateOf(FieldKind.TEXT.name) }
    val kind = FieldKind.valueOf(kindName)
    var choices by rememberSaveable(state.docType) { mutableStateOf("") }
    // Cleared only when the field list changes, which is when one was really added. A name the inbox refuses (a duplicate, say)
    // stays in the box, so the person can correct it rather than type it again. The list last seen is kept across a rotation, so a
    // rotation does not clear the name that is being typed.
    var listedAs by rememberSaveable(state.docType) { mutableStateOf(state.fieldDefs.joinToString(",") { it.id }) }
    LaunchedEffect(state.fieldDefs) {
        val listed = state.fieldDefs.joinToString(",") { it.id }
        if (listed != listedAs) {
            listedAs = listed
            name = ""
        }
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        item {
            Text(
                text = stringResource(R.string.os_feature_inbox_impl_fields_type),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DocumentType.entries.filter { it != DocumentType.UNKNOWN }.forEach { type ->
                    OsChip(
                        text = stringResource(typeLabelRes(type)),
                        selected = state.docType == type,
                        onClick = { onAction(InboxAction.SelectDocType(type)) },
                    )
                }
            }
        }
        if (state.fieldDefs.isEmpty()) {
            item {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_inbox_impl_fields_empty_title),
                    message = stringResource(R.string.os_feature_inbox_impl_fields_empty_message),
                )
            }
        }
        items(state.fieldDefs, key = { it.id }) { def ->
            FieldRow(def, onAction)
        }
        item {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_inbox_impl_fields_name)) },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
            Text(
                text = stringResource(R.string.os_feature_inbox_impl_fields_kind),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldKind.entries.forEach { option ->
                    OsChip(
                        text = stringResource(fieldKindLabel(option)),
                        selected = kind == option,
                        onClick = { kindName = option.name },
                    )
                }
            }
            if (kind == FieldKind.CHOICE) {
                OutlinedTextField(
                    value = choices,
                    onValueChange = { choices = it },
                    label = { Text(stringResource(R.string.os_feature_inbox_impl_fields_choices)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_inbox_impl_fields_add),
                onClick = { onAction(InboxAction.AddField(name, kind, choices.split('\n'))) },
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun FieldRow(def: CustomFieldDef, onAction: (InboxAction) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text = def.name, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(fieldKindLabel(def.kind)),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_inbox_impl_fields_remove),
            onClick = { onAction(InboxAction.RemoveField(def.id)) },
        )
    }
}

@Composable
private fun reasonText(reason: Reason): String = when (reason.code) {
    Reason.DATE_UNLABELLED -> stringResource(R.string.os_feature_inbox_impl_why_date_unlabelled, reason.detail)
    Reason.TITLE_LINE -> stringResource(R.string.os_feature_inbox_impl_why_title_line, reason.detail)
    Reason.NAME_FROM_TEXT -> stringResource(R.string.os_feature_inbox_impl_why_name_from_text, reason.detail)
    Reason.IDENTIFIER_IBAN -> stringResource(R.string.os_feature_inbox_impl_why_identifier_iban, reason.detail)
    Reason.IDENTIFIER_TAX_ID -> stringResource(R.string.os_feature_inbox_impl_why_identifier_tax, reason.detail)
    Reason.LETTERHEAD_CORRESPONDENT -> stringResource(R.string.os_feature_inbox_impl_why_letterhead, reason.detail)
    Reason.REPEATED_ISSUER -> stringResource(R.string.os_feature_inbox_impl_why_repeated_issuer, reason.detail)
    Reason.LEARNED_LABEL -> stringResource(R.string.os_feature_inbox_impl_why_learned)
    Reason.LOGO_MATCH -> stringResource(R.string.os_feature_inbox_impl_why_logo)
    Reason.RULE_HELD -> stringResource(R.string.os_feature_inbox_impl_why_rule_held, reason.detail)
    Reason.CUSTOM_LABELLED -> stringResource(R.string.os_feature_inbox_impl_why_custom_labelled, reason.detail)
    Reason.CUSTOM_FROM_DATE -> stringResource(R.string.os_feature_inbox_impl_why_custom_from_date, reason.detail)
    else -> stringResource(R.string.os_feature_inbox_impl_why_generic)
}

private fun tabLabel(tab: InboxTab): Int = when (tab) {
    InboxTab.REVIEW -> R.string.os_feature_inbox_impl_tab_review
    InboxTab.HISTORY -> R.string.os_feature_inbox_impl_tab_history
    InboxTab.PEOPLE -> R.string.os_feature_inbox_impl_tab_people
    InboxTab.FIELDS -> R.string.os_feature_inbox_impl_tab_fields
}

private fun kindLabel(kind: String): Int = when {
    SuggestionKinds.fieldIdOf(kind) != null -> R.string.os_feature_inbox_impl_kind_field
    kind == SuggestionKinds.RULE -> R.string.os_feature_inbox_impl_kind_rule
    kind == SuggestionKinds.NAME -> R.string.os_feature_inbox_impl_kind_name
    kind == SuggestionKinds.DATE -> R.string.os_feature_inbox_impl_kind_date
    kind == SuggestionKinds.TITLE -> R.string.os_feature_inbox_impl_kind_title
    kind == SuggestionKinds.CORRESPONDENT -> R.string.os_feature_inbox_impl_kind_correspondent
    kind == SuggestionKinds.FOLDER -> R.string.os_feature_inbox_impl_kind_folder
    kind == SuggestionKinds.TAG -> R.string.os_feature_inbox_impl_kind_tag
    kind == SuggestionKinds.TYPE -> R.string.os_feature_inbox_impl_kind_type
    else -> R.string.os_feature_inbox_impl_kind_other
}

/** The judgement a suggestion shows in place of its score: "Very likely" from 90 %, otherwise "Likely". */
@StringRes
private fun confidenceLabelRes(confidence: Float): Int =
    if (confidence >= VERY_LIKELY_AT) R.string.os_feature_inbox_impl_confidence_very_likely else R.string.os_feature_inbox_impl_confidence

private const val VERY_LIKELY_AT = 0.9f

/** A document type's name, as its chip shows it. Raw ids are never printed. */
@StringRes
private fun typeLabelRes(type: DocumentType): Int = when (type) {
    DocumentType.UNKNOWN -> R.string.os_feature_inbox_impl_type_unknown
    DocumentType.DOCUMENT -> R.string.os_feature_inbox_impl_type_document
    DocumentType.RECEIPT -> R.string.os_feature_inbox_impl_type_receipt
    DocumentType.ID_CARD -> R.string.os_feature_inbox_impl_type_id_card
    DocumentType.BOOK -> R.string.os_feature_inbox_impl_type_book
    DocumentType.WHITEBOARD -> R.string.os_feature_inbox_impl_type_whiteboard
    DocumentType.BUSINESS_CARD -> R.string.os_feature_inbox_impl_type_business_card
    DocumentType.BARCODE -> R.string.os_feature_inbox_impl_type_barcode
    DocumentType.PASSPORT -> R.string.os_feature_inbox_impl_type_passport
    DocumentType.PHOTO -> R.string.os_feature_inbox_impl_type_photo
    DocumentType.TABLE -> R.string.os_feature_inbox_impl_type_table
    DocumentType.EVIDENCE -> R.string.os_feature_inbox_impl_type_evidence
}

/** What a suggestion's value reads as on screen: a type's name for a type, and the value itself for every other kind. */
@Composable
private fun displayValue(kind: String, raw: String): String =
    if (kind == SuggestionKinds.TYPE) stringResource(typeLabelRes(DocumentType.fromId(raw))) else raw

/**
 * A history value as the row shows it: the stored value of a change, with its type name where it is a type, and the name where the
 * stored value is the id of a folder, a tag or a correspondent (A9e-021). An id that is not in [names] (a deleted folder) shows as stored.
 */
@Composable
private fun historyValue(kind: String, raw: String, names: Map<String, String>): String =
    displayValue(kind, plainHistoryValue(kind, if (kind in NAMED_HISTORY_KINDS) names[raw] ?: raw else raw))

/** The kinds whose history value is an id, which a row names (A9e-021). */
private val NAMED_HISTORY_KINDS = setOf(SuggestionKinds.FOLDER, SuggestionKinds.TAG, SuggestionKinds.CORRESPONDENT)

/**
 * The part of a stored history value a person reads. A date's value is kept with its confidence after a unit separator (the domain
 * writes it that way, so an undo can restore both); the row shows only the date.
 */
internal fun plainHistoryValue(kind: String, raw: String): String =
    if (kind == SuggestionKinds.DATE) raw.substringBefore(DATE_STATE_SEPARATOR) else raw

private const val DATE_STATE_SEPARATOR = '\u001F'

private fun fieldKindLabel(kind: FieldKind): Int = when (kind) {
    FieldKind.TEXT -> R.string.os_feature_inbox_impl_kind_text
    FieldKind.NUMBER -> R.string.os_feature_inbox_impl_kind_number
    FieldKind.DATE -> R.string.os_feature_inbox_impl_kind_date_field
    FieldKind.MONEY -> R.string.os_feature_inbox_impl_kind_money
    FieldKind.CHOICE -> R.string.os_feature_inbox_impl_kind_choice
}

private fun noticeText(notice: InboxNotice): Int = when (notice) {
    InboxNotice.ACCEPTED -> R.string.os_feature_inbox_impl_notice_accepted
    InboxNotice.REJECTED -> R.string.os_feature_inbox_impl_notice_rejected
    InboxNotice.UNDONE -> R.string.os_feature_inbox_impl_notice_undone
    InboxNotice.REFUSED -> R.string.os_feature_inbox_impl_notice_refused
}
