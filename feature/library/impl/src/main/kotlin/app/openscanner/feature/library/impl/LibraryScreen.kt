// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.BadgeTone
import app.openscanner.core.designsystem.component.ButtonTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PageStackThumbnail
import app.openscanner.core.designsystem.component.StatusBadge
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.motion.riseIn
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.ui.BadgeToneHint
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.badgeTone
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.statusLabelRes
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
    LaunchedEffect(state.lastTrashed) {
        if (state.lastTrashed == null) return@LaunchedEffect
        undoHost?.showUndo(trashedMessage, undoLabel) { viewModel.onAction(LibraryAction.UndoTrash) }
        viewModel.onAction(LibraryAction.DismissUndo)
    }

    OsScreen(
        title = stringResource(R.string.os_feature_library_impl_library_title),
        modifier = modifier,
        trailing = {
            // Bringing files in is the library's job (FR-LIB-001), so its door is here beside the trash's.
            OsChip(text = stringResource(R.string.os_feature_library_impl_import_action), onClick = onImport)
            if (state.trashCount > 0) {
                OsChip(
                    text = stringResource(R.string.os_feature_library_impl_trash_action) +
                        " - " + state.trashCount,
                    onClick = onOpenTrash,
                )
            }
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            SearchField(
                onClick = onSearch,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )

            state.recoverableDraft?.let { draft ->
                DraftRecoveryBanner(
                    draft = draft,
                    onResume = { onResumeDraft(draft.id) },
                    onDiscard = { viewModel.onAction(LibraryAction.DiscardDraft(draft.id)) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            if (state.isEmpty) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_library_impl_empty_title),
                        message = stringResource(R.string.os_feature_library_impl_empty_message),
                        icon = Icons.Filled.Search,
                        action = {
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_library_impl_scan_action),
                                onClick = onScan,
                                // **`INK`, because the board says "Saffron used only on the orb" (1.2-06).**
                                // The orb sits docked a few centimetres below this button and is the one accent
                                // this screen is allowed; a second Saffron fill would split exactly the
                                // attention the orb exists to take. The empty state's own copy already points
                                // at the orb below, so a neutral button that also works is the honest reading
                                // rather than a lost call to action.
                                tone = ButtonTone.INK,
                            )
                        },
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    // Leave room for the floating dock.
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 148.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "recent-header") {
                        Text(
                            text = stringResource(R.string.os_feature_library_impl_recent_header)
                                .uppercase(),
                            color = OsTheme.colors.inkFaint,
                            style = AppType.sectionHeader,
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                    }
                    items(
                        items = state.documents,
                        key = { it.id.value },
                        contentType = { "document" },
                    ) { document ->
                        // `indexOf` rather than the lazy list's own index: `items` gives the position within
                        // the *visible* range, so a scrolled list would restart the stagger at zero and the
                        // rows below the fold would arrive again. The document's own position is what the
                        // board means by "in order".
                        val position = state.documents.indexOfFirst { it.id == document.id }
                        DocumentRow(
                            document = document,
                            onClick = { onOpenDocument(document.id) },
                            onTrash = { viewModel.onAction(LibraryAction.TrashDocument(document.id)) },
                            onRetry = { viewModel.onAction(LibraryAction.Retry(document.id)) },
                            modifier = Modifier.riseIn(index = position),
                        )
                    }
                }
            }
        }
    }
}

/** One document: page stack, title, metadata and the row's own delete affordance. */
@Composable
private fun DocumentRow(
    document: Document,
    onClick: () -> Unit,
    onTrash: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The interaction source is hoisted so both the press scale and the page-stack fan read the *same*
    // press. Two sources would be two answers to "is this row held", which is how a fan opens while the row
    // is not scaled â€” a small inconsistency that reads as a bug.
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageStackThumbnail(pageCount = document.pageCount, interaction = interaction) {
            // The first page, from the thumbnail file the pipeline wrote; the paper colour shows until it exists.
            PageThumbnail(path = document.coverThumbPath, contentDescription = null, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = document.metadataLine(),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (document.processingState != ProcessingState.IDLE) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(
                        text = stringResource(document.processingState.statusLabelRes()),
                        tone = document.processingState.badgeTone().toBadgeTone(),
                    )
                    // A run that failed offers another go: what failed is the text of some page or a render, and the
                    // pipeline keeps whatever succeeded, so a retry starts where the last run stopped.
                    if (document.processingState == ProcessingState.FAILED) {
                        OsTextButton(
                            text = stringResource(R.string.os_feature_library_impl_retry_action),
                            onClick = onRetry,
                        )
                    }
                }
            }
        }
        Icon(
            imageVector = Icons.Filled.Delete,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_delete,
            ),
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(percent = 50))
                .clickable(role = Role.Button, onClick = onTrash)
                .padding(14.dp),
        )
    }
}

private fun BadgeToneHint.toBadgeTone(): BadgeTone = when (this) {
    BadgeToneHint.NEUTRAL -> BadgeTone.NEUTRAL
    BadgeToneHint.ACTIVE -> BadgeTone.ACTIVE
    BadgeToneHint.SUCCESS -> BadgeTone.SUCCESS
    BadgeToneHint.ERROR -> BadgeTone.ERROR
}

/** "12 pages - 4.2 MB - 7 Oct 14:05", the line the library shows under every title. */
@Composable
private fun Document.metadataLine(): String {
    val pages = pluralStringResource(
        R.plurals.os_feature_library_impl_pages,
        pageCount,
        pageCount,
    )
    val context = LocalContext.current
    val size = remember(sizeBytes, context) {
        android.text.format.Formatter.formatShortFileSize(context, sizeBytes)
    }
    val stamp = remember(updatedAt) {
        metadataStamp().format(
            java.time.LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()),
                ZoneId.systemDefault(),
            ),
        )
    }
    return stringResource(R.string.os_feature_library_impl_size_and_pages, pages, "$size - $stamp")
}

/**
 * The pattern is resolved per call rather than cached in a field: the user can change the system
 * language while the app is running, and a date stamped in the previous locale would be wrong.
 */
private fun metadataStamp(): DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.getDefault())

/**
 * The search field that opens search (FR-LIB-007). It is a button rather than a text field: tapping
 * it opens the dedicated search screen, which owns the query and the grouped results.
 */
@Composable
private fun SearchField(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_library_impl_search_hint)
    val description = stringResource(R.string.os_feature_library_impl_cd_search)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .background(OsTheme.colors.surfaceRaised)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = OsTheme.colors.inkMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(text = label, color = OsTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The draft-recovery card (FR-CAP-011).
 *
 * **It floats, so it is glass** (M1 task 1.2-06, `docs/design/README.md`): the dock, the Scan orb, the resume
 * card and the camera controls are the four glass surfaces, and everything else sits flat on paper. It was a
 * flat `accentSoft` fill, which put it with the paper — and a flat accent panel is also a second Saffron thing
 * on a screen that is allowed one.
 *
 * The glass state is remembered per card rather than hoisted: this is the only surface inside the library's
 * scrolling body, and the shell's shared `GlassState` backs the dock. Two sources for one blur would double
 * the capture cost for no visual gain.
 */
@Composable
private fun DraftRecoveryBanner(
    draft: Document,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassState = rememberGlassState()
    GlassSurface(
        state = glassState,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OsTheme.shape.card),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.os_feature_library_impl_resume_title),
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = pluralStringResource(
                    R.plurals.os_feature_library_impl_resume_message,
                    draft.pageCount,
                    draft.title,
                    draft.pageCount,
                ),
                color = OsTheme.colors.onGlassMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_library_impl_resume_action),
                    onClick = onResume,
                    // Ink, not accent: this card is already on a screen whose one Saffron thing is the orb,
                    // and it is itself one of the four glass surfaces (1.2-06).
                    tone = ButtonTone.INK,
                )
                Spacer(Modifier.width(8.dp))
                OsTextButton(
                    text = stringResource(R.string.os_feature_library_impl_discard_action),
                    onClick = onDiscard,
                    color = OsTheme.colors.onGlassMuted,
                )
            }
        }
    }
}
