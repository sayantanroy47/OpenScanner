// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ButtonTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.motion.riseIn
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.statusLabelRes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The library screen (FR-LIB-001, FR-LIB-005, FR-LIB-006).
 *
 * A search field at the top, the recent documents as page stacks, the draft-recovery banner and the
 * empty state that teaches the first scan. Documents come from Room, so anything the pipeline or the
 * camera writes shows up here without an event bus (ARD 9).
 *
 * **The screen no longer receives a repository or an actions object (1.1-19 step 5).** It used to take
 * both and hand them to `LibraryViewModel`; now the ViewModel carries `@Inject`/`@ViewModelKey` and the
 * graph supplies them, so `osViewModel<LibraryViewModel>()` needs no lambda. That is the migration's
 * whole point â€” a screen's signature shrinks to the callbacks that are genuinely the screen's, which is
 * also what a screenshot test has to construct.
 */
@Composable
fun LibraryScreen(
    onOpenDocument: (DocumentId) -> Unit,
    onOpenTrash: () -> Unit,
    onScan: () -> Unit,
    onResumeDraft: (DocumentId) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    undoHost: UndoHost? = null,
    onImport: () -> Unit = {},
) {
    val viewModel = osViewModel<LibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The undo snackbar is the app's answer to a destructive action (FR-UX-005).
    val trashedMessage = stringResource(R.string.os_feature_library_impl_trashed_message)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val trashedSeveral = pluralStringResource(
        R.plurals.os_feature_library_impl_trashed_several,
        state.lastTrashedCount,
        state.lastTrashedCount,
    )
    LaunchedEffect(state.lastTrashed) {
        if (state.lastTrashed == null) return@LaunchedEffect
        val message = if (state.lastTrashedCount > 1) trashedSeveral else trashedMessage
        val ids = state.lastTrashedIds
        undoHost?.showUndo(message, undoLabel) { viewModel.onAction(LibraryAction.UndoTrash(ids)) }
        viewModel.onAction(LibraryAction.DismissUndo)
    }
    val mergedMessage = state.justMerged?.let { pluralStringResource(R.plurals.os_feature_library_impl_merged, it, it) }
    LaunchedEffect(state.justMerged) {
        if (mergedMessage == null) return@LaunchedEffect
        undoHost?.showUndo(mergedMessage, undoLabel) { viewModel.onAction(LibraryAction.UndoMerge) }
        viewModel.onAction(LibraryAction.DismissMerge)
    }
    // Back leaves the selection before it leaves the screen.
    BackHandler(enabled = state.selecting) { viewModel.onAction(LibraryAction.ClearSelection) }

    val context = LocalContext.current
    val librarySize = remember(state.libraryBytes, context) {
        android.text.format.Formatter.formatShortFileSize(context, state.libraryBytes)
    }
    OsScreen(
        title = stringResource(R.string.os_feature_library_impl_library_title),
        titleStyle = MaterialTheme.typography.displaySmall,
        // "214 documents · 1.2 GB on this phone", the board's line under the title.
        subtitle = if (state.loading || state.documents.isEmpty()) {
            null
        } else {
            pluralStringResource(
                R.plurals.os_feature_library_impl_count_line,
                state.documents.size,
                state.documents.size,
                librarySize,
            )
        },
        modifier = modifier,
        trailing = {
            // Bringing files in is the library's job (FR-LIB-001), so its door is here beside the trash's.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.trashCount > 0) {
                    OsChip(
                        text = stringResource(R.string.os_feature_library_impl_trash_action) +
                            " " + state.trashCount,
                        onClick = onOpenTrash,
                    )
                }
                OsChip(text = stringResource(R.string.os_feature_library_impl_import_action), onClick = onImport)
            }
        },
    ) { contentModifier ->
        val groups = rememberGroups(state.documents)
        val glass = rememberGlassState()
        Box(contentModifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize().glassSource(glass),
                // Leave room for the floating dock.
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 148.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                    SearchField(onClick = onSearch, modifier = Modifier.riseIn(index = 0))
                }
                state.recoverableDraft?.let { draft ->
                    item(key = "resume", span = { GridItemSpan(maxLineSpan) }) {
                        ResumeCard(
                            draft = draft,
                            onResume = { onResumeDraft(draft.id) },
                            onDiscard = { viewModel.onAction(LibraryAction.DiscardDraft(draft.id)) },
                            modifier = Modifier.riseIn(index = 1),
                        )
                    }
                }
                if (state.isEmpty) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_library_impl_empty_title),
                            message = stringResource(R.string.os_feature_library_impl_empty_message),
                            icon = OsIcons.Scan,
                            modifier = Modifier.padding(top = 96.dp),
                            action = {
                                OsPrimaryButton(
                                    text = stringResource(R.string.os_feature_library_impl_scan_action),
                                    onClick = onScan,
                                    // Ink: the orb docked below is this screen's one Saffron thing (1.2-06).
                                    tone = ButtonTone.INK,
                                )
                            },
                        )
                    }
                }
                var position = 2
                groups.forEach { group ->
                    item(key = "header-${group.kind}", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = stringResource(group.kind.label),
                            color = OsTheme.colors.inkFaint,
                            style = AppType.sectionHeader,
                            modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                        )
                    }
                    group.documents.forEach { document ->
                        val index = position++
                        item(key = document.id.value, contentType = "document") {
                            val toggle = { viewModel.onAction(LibraryAction.ToggleSelected(document.id)) }
                            DocumentCard(
                                document = document,
                                group = group.kind,
                                selected = document.id in state.selected,
                                // While choosing, a tap chooses; otherwise it opens. A long press always chooses.
                                onClick = if (state.selecting) toggle else ({ onOpenDocument(document.id) }),
                                onSelect = toggle,
                                onTrash = { viewModel.onAction(LibraryAction.TrashDocument(document.id)) },
                                onRetry = { viewModel.onAction(LibraryAction.Retry(document.id)) },
                                modifier = Modifier.riseIn(index = index),
                            )
                        }
                    }
                }
            }
            if (state.selecting) {
                SelectionBar(
                    glass = glass,
                    count = state.selected.size,
                    onClear = { viewModel.onAction(LibraryAction.ClearSelection) },
                    onMerge = { viewModel.onAction(LibraryAction.MergeSelected) },
                    onTrash = { viewModel.onAction(LibraryAction.TrashSelected) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 118.dp),
                )
            }
        }
    }
}

/**
 * What can be done with the chosen documents (M1 1.18-03): merge them into the first one chosen, or move them all to the trash.
 * A glass bar over the grid, above the dock; Clear comes first, beside the count, as on the document screen.
 */
@Composable
private fun SelectionBar(
    glass: GlassState,
    count: Int,
    onClear: () -> Unit,
    onMerge: () -> Unit,
    onTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_library_impl_clear_selection),
                onClick = onClear,
            )
            Text(
                text = pluralStringResource(R.plurals.os_feature_library_impl_selected_count, count, count),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium.tabular(),
                modifier = Modifier.weight(1f),
            )
            if (count > 1) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_library_impl_merge_action),
                    color = OsTheme.colors.ink,
                    onClick = onMerge,
                )
            }
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete),
                color = OsTheme.colors.error,
                onClick = onTrash,
            )
        }
    }
}

/** The board's three groups. A document belongs to the first one whose window contains its last change. */
private enum class Group(@param:StringRes val label: Int) {
    TODAY(R.string.os_feature_library_impl_group_today),
    WEEK(R.string.os_feature_library_impl_group_week),
    EARLIER(R.string.os_feature_library_impl_group_earlier),
}

private data class DocumentGroup(val kind: Group, val documents: List<Document>)

@Composable
private fun rememberGroups(documents: List<Document>): List<DocumentGroup> = remember(documents) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    documents
        .groupBy { document ->
            val day = Instant.ofEpochMilli(document.updatedAt.toEpochMilliseconds()).atZone(zone).toLocalDate()
            when {
                day == today -> Group.TODAY
                day.isAfter(today.minusDays(7)) -> Group.WEEK
                else -> Group.EARLIER
            }
        }
        .toSortedMap()
        .map { (kind, list) -> DocumentGroup(kind, list) }
}

/**
 * One document, as the board's library card: its pages as a paper stack, the title, and a short line — the page
 * count and a time that suits the group (09:12 today, a weekday this week, a date before that). A document that is
 * still being read or failed says so under it; one that is done says nothing.
 *
 * A long press chooses it (and others, to merge or delete together), so the grid stays free of per-card buttons; a screen
 * reader also gets Delete as an action.
 */
@Composable
private fun DocumentCard(
    document: Document,
    group: Group,
    selected: Boolean,
    onClick: () -> Unit,
    onSelect: () -> Unit,
    onTrash: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The interaction source is hoisted so the press scale and the stack's fan read the *same* press.
    val interaction = remember { MutableInteractionSource() }
    val trashLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete)
    val selectLabel = stringResource(R.string.os_feature_library_impl_select_action)
    Column(
        modifier
            .fillMaxWidth()
            .pressScale(interaction)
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
                customActions = listOf(
                    CustomAccessibilityAction(trashLabel) {
                        onTrash()
                        true
                    },
                )
            },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PaperStack(
            pageCount = document.pageCount,
            interaction = interaction,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, end = 8.dp)
                .height(186.dp)
                .then(
                    if (selected) Modifier.border(2.5.dp, OsTheme.colors.ink, RoundedCornerShape(6.dp)) else Modifier,
                ),
        ) {
            // The first page, from the thumbnail file the pipeline wrote; white paper shows until it exists.
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
            )
        }
        Column {
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = document.cardLine(group),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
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

/** The board's "Reading text" line: a short bar and the label, while the pipeline works on a document. */
@Composable
private fun ReadingLine(text: String) {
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

/** "3 pages · 09:12": the page count and the time in the form the card's group calls for. */
@Composable
private fun Document.cardLine(group: Group): String {
    val pages = pluralStringResource(R.plurals.os_feature_library_impl_pages, pageCount, pageCount)
    val stamp = remember(updatedAt, group) {
        val time = Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault())
        val pattern = when (group) {
            Group.TODAY -> "HH:mm"
            Group.WEEK -> "EEE"
            Group.EARLIER -> "d MMM"
        }
        // Resolved per call: the user can change the system language while the app runs.
        DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(time)
    }
    return stringResource(R.string.os_feature_library_impl_size_and_pages, pages, stamp)
}

/**
 * The search field that opens search (FR-LIB-007): the board's soft field, 48dp tall with 16dp corners. It is a
 * button rather than a text field; tapping it opens the search screen, which owns the query and the results.
 */
@Composable
private fun SearchField(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_library_impl_search_hint)
    val description = stringResource(R.string.os_feature_library_impl_cd_search)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = OsIcons.Search,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
        )
    }
}

/**
 * The resume card (FR-CAP-011): the unfinished scan's pages, "Unfinished scan", how many pages and from when, and a
 * chevron — the board's one glass card in the library. Tapping it resumes; the small cross discards the draft.
 *
 * The glass state is remembered per card rather than hoisted: the shell's shared state backs the dock, and two
 * sources for one blur would double the capture cost for no visual gain.
 */
@Composable
private fun ResumeCard(
    draft: Document,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassState = rememberGlassState()
    val since = remember(draft.updatedAt) {
        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .format(Instant.ofEpochMilli(draft.updatedAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault()))
    }
    GlassSurface(
        state = glassState,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onResume)
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PaperStack(
                pageCount = draft.pageCount,
                modifier = Modifier.padding(top = 6.dp, end = 6.dp).size(width = 38.dp, height = 50.dp),
            ) {
                PageThumbnail(path = draft.coverThumbPath, contentDescription = null, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_resume_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_library_impl_resume_line,
                        draft.pageCount,
                        draft.pageCount,
                        since,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular(),
                )
            }
            Icon(
                imageVector = OsIcons.ChevronRight,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(20.dp),
            )
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_library_impl_cd_discard_draft),
                onClick = onDiscard,
                tint = OsTheme.colors.inkFaint,
                size = 44.dp,
            )
        }
    }
}
