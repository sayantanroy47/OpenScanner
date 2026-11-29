// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The comments of the document (FR-ANN-009, FR-ANN-012, FR-ANN-013): every annotation grouped into threads, filtered by
 * status and reviewer and sorted as the person chooses. A tap on a thread selects it, and then its status and a reply are
 * offered. Below the threads: the reviewer's name, the summary to share, and the document tools.
 */
@Composable
internal fun AnnotateCommentsPanel(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    onExportAnnotations: (Boolean) -> Unit,
    onImportAnnotations: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui = state.annotate
    val threads = remember(ui.listed) { CommentThreads.build(ui.listed) }
    val visible = remember(threads, ui.commentStatuses, ui.commentAuthor, ui.commentSort) {
        CommentThreads.sort(CommentThreads.filter(threads, ui.commentStatuses, ui.commentAuthor), ui.commentSort)
    }
    val context = LocalContext.current
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(BAR_INSET),
        shape = BAR_SHAPE,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = PANEL_MAX)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_list_title),
                style = AppType.pageCounter,
                color = OsTheme.colors.ink,
            )
            if (ui.listed.isEmpty()) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_list_empty),
                    style = AppType.pageCounter,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                CommentFilters(ui = ui, authors = CommentThreads.authors(threads), onAction = onAction)
                if (visible.isEmpty()) {
                    Text(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_comments_none),
                        style = AppType.pageCounter,
                        color = OsTheme.colors.inkMuted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    CommentThreadList(threads = visible, selection = ui.selection, onAction = onAction)
                    OsSecondaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_share_summary),
                        onClick = { shareSummary(context, state.title, visible) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
            ReviewerName(name = ui.recent.reviewer, onAction = onAction)
            AnnotateReviewTools(
                page = state.currentPage,
                onAction = onAction,
                onExport = onExportAnnotations,
                onImport = onImportAnnotations,
            )
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_close),
                onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.ShowList(false))) },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** The status filter, the reviewer filter and the order, each a row of chips under its heading. */
@Composable
private fun CommentFilters(ui: AnnotateUi, authors: List<String>, onAction: (PdfViewerAction) -> Unit) {
    val unnamed = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_reviewer_unnamed)
    FilterHeading(stringResource(ViewerR.string.os_feature_viewer_impl_annotate_filter_status_heading))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_filter_all),
            selected = ui.commentStatuses.isEmpty(),
            onClick = {
                onAction(PdfViewerAction.Annotate(AnnotateAction.SetCommentFilter(emptySet(), ui.commentAuthor)))
            },
            modifier = CHIP_MODIFIER,
        )
        FILTER_STATUSES.forEach { status ->
            OsChip(
                text = stringResource(filterLabelResource(status)),
                selected = status in ui.commentStatuses,
                onClick = {
                    val statuses = toggleStatus(ui.commentStatuses, status)
                    onAction(PdfViewerAction.Annotate(AnnotateAction.SetCommentFilter(statuses, ui.commentAuthor)))
                },
                modifier = CHIP_MODIFIER,
            )
        }
    }
    FilterHeading(stringResource(ViewerR.string.os_feature_viewer_impl_annotate_filter_reviewer_heading))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_reviewer_all),
            selected = ui.commentAuthor == null,
            onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetCommentFilter(ui.commentStatuses, null))) },
            modifier = CHIP_MODIFIER,
        )
        authors.forEach { author ->
            OsChip(
                text = author.trim().ifEmpty { unnamed },
                selected = ui.commentAuthor == author,
                onClick = {
                    onAction(PdfViewerAction.Annotate(AnnotateAction.SetCommentFilter(ui.commentStatuses, author)))
                },
                modifier = CHIP_MODIFIER,
            )
        }
    }
    FilterHeading(stringResource(ViewerR.string.os_feature_viewer_impl_annotate_filter_order_heading))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThreadSort.entries.forEach { sort ->
            OsChip(
                text = stringResource(sortLabelResource(sort)),
                selected = ui.commentSort == sort,
                onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetCommentSort(sort))) },
                modifier = CHIP_MODIFIER,
            )
        }
    }
}

@Composable
private fun FilterHeading(text: String) {
    Text(
        text = text,
        style = AppType.sectionHeader,
        color = OsTheme.colors.inkFaint,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun CommentThreadList(
    threads: List<CommentThread>,
    selection: PdfAnnotation?,
    onAction: (PdfViewerAction) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = THREADS_MAX_HEIGHT)) {
        items(threads, key = { "${it.page}-${it.root.id}" }) { thread ->
            CommentThreadRow(thread = thread, selected = thread.holds(selection), onAction = onAction)
        }
    }
}

/**
 * One thread: its reviewer's colour, the page and reviewer, the comment, the reply count and the status. Selected, it shows
 * its actions.
 */
@Composable
private fun CommentThreadRow(thread: CommentThread, selected: Boolean, onAction: (PdfViewerAction) -> Unit) {
    val context = LocalContext.current
    val root = thread.root
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = ROW_MIN_HEIGHT)
                .clip(RoundedCornerShape(OsTheme.shape.chip))
                .background(if (selected) OsTheme.colors.field else Color.Transparent)
                .clickable(role = Role.Button) {
                    onAction(PdfViewerAction.Annotate(AnnotateAction.Select(root.page, root.id)))
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReviewerDot(author = thread.author)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = threadHead(thread),
                    style = AppType.pageCounter,
                    color = OsTheme.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = root.contents.trim().ifEmpty { kindLabel(root) },
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        ViewerR.string.os_feature_viewer_impl_annotate_thread_meta,
                        stringResource(statusLabelResource(thread.status)),
                        repliesText(context, thread.replies.size),
                    ),
                    style = AppType.metadata,
                    color = OsTheme.colors.inkFaint,
                )
            }
        }
        if (selected) {
            ThreadActions(thread = thread, onAction = onAction)
        }
    }
}

/** The status of a selected thread, set on its root, and the reply to it. */
@Composable
private fun ThreadActions(thread: CommentThread, onAction: (PdfViewerAction) -> Unit) {
    val root = thread.root
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        STATUS_CHOICES.forEach { status ->
            OsChip(
                text = stringResource(statusLabelResource(status)),
                selected = thread.status == status,
                onClick = { onAction(PdfViewerAction.Annotate(AnnotateAction.SetStatus(root.page, root.id, status))) },
                modifier = CHIP_MODIFIER,
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OsTextButton(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_thread_reply),
            color = OsTheme.colors.accent,
            onClick = {
                onAction(PdfViewerAction.Annotate(AnnotateAction.Select(root.page, root.id)))
                onAction(PdfViewerAction.Annotate(AnnotateAction.ReplyToSelection))
            },
        )
    }
}

@Composable
private fun ReviewerDot(author: String) {
    val description = if (author.isBlank()) {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_thread_dot_unnamed)
    } else {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_thread_dot, author.trim())
    }
    Box(
        modifier = Modifier
            .size(DOT_SIZE)
            .semantics { contentDescription = description }
            .background(CommentThreads.colorOf(author).toColor(), CircleShape),
    )
}

@Composable
private fun threadHead(thread: CommentThread): String {
    val author = thread.author.trim()
    return if (author.isEmpty()) {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_thread_head_unnamed, thread.page + 1)
    } else {
        stringResource(ViewerR.string.os_feature_viewer_impl_annotate_thread_head, thread.page + 1, author)
    }
}

/**
 * The reviewer's name, the author of the comments and stamps made from now on. It is saved when the field loses focus, when
 * Done is pressed on the keyboard, and when the panel is left, and only when the name has changed. The name typed is not lost
 * by a Close that does not first take focus out of the field.
 */
@Composable
private fun ReviewerName(name: String, onAction: (PdfViewerAction) -> Unit) {
    var text by rememberSaveable(name) { mutableStateOf(name) }
    val latestText by rememberUpdatedState(text)
    val latestName by rememberUpdatedState(name)
    val latestOnAction by rememberUpdatedState(onAction)
    var focused by remember { mutableStateOf(false) }
    fun save() {
        if (latestText.trim() != latestName) {
            latestOnAction(PdfViewerAction.Annotate(AnnotateAction.SetReviewer(latestText)))
        }
    }
    DisposableEffect(Unit) {
        onDispose { save() }
    }
    OsTextField(
        value = text,
        onValueChange = { text = it },
        label = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_reviewer_field),
        keyboardActions = KeyboardActions(onDone = { save() }),
        modifier = Modifier.padding(top = 12.dp).onFocusChanged { focus ->
            if (focused && !focus.hasFocus) save()
            focused = focus.hasFocus
        },
    )
}

/** Hands the threads to the system share sheet as plain text, under the document's title (FR-ANN-009). */
private fun shareSummary(context: Context, title: String, threads: List<CommentThread>) {
    val labels = SummaryLabels(
        page = { context.getString(ViewerR.string.os_feature_viewer_impl_annotate_list_page, it) },
        status = { context.getString(statusLabelResource(it)) },
        replies = { repliesText(context, it) },
        untitled = context.getString(ViewerR.string.os_feature_viewer_impl_annotate_thread_untitled),
    )
    val heading = title.ifBlank { context.getString(ViewerR.string.os_feature_viewer_impl_untitled) }
    val text = CommentSummary.text(heading, threads, labels)
    shareText(context, text, context.getString(ViewerR.string.os_feature_viewer_impl_share_title))
}

private fun repliesText(context: Context, count: Int): String = when (count) {
    0 -> context.getString(ViewerR.string.os_feature_viewer_impl_annotate_replies_none)
    1 -> context.getString(ViewerR.string.os_feature_viewer_impl_annotate_replies_one)
    else -> context.resources.getQuantityString(ViewerR.plurals.os_feature_viewer_impl_annotate_replies_many, count, count)
}

/** Whether [annotation] is the root of this thread or one of its replies: the thread then holds the selection. */
private fun CommentThread.holds(annotation: PdfAnnotation?): Boolean {
    if (annotation == null || annotation.page != page) return false
    return annotation.id == root.id || replies.any { it.id == annotation.id }
}

/**
 * The statuses the filter offers: every review status, the state of a comment nobody has reviewed too, so the list can show the
 * comments still open (R07a-013).
 */
internal val FILTER_STATUSES: List<ReviewStatus> = ReviewStatus.entries.toList()

/** The words the status filter names a status by: an unreviewed comment is "Unreviewed" there, where a thread's own status reads "No status". */
internal fun filterLabelResource(status: ReviewStatus): Int =
    if (status == ReviewStatus.NONE) ViewerR.string.os_feature_viewer_impl_annotate_filter_unreviewed else statusLabelResource(status)

/** The statuses a thread can be set to, in the order its actions show them. */
private val STATUS_CHOICES: List<ReviewStatus> = listOf(
    ReviewStatus.ACCEPTED,
    ReviewStatus.REJECTED,
    ReviewStatus.CANCELLED,
    ReviewStatus.COMPLETED,
    ReviewStatus.NONE,
)

/** [current] with [status] taken out when it is there, and put in when it is not: the filter is a set of choices. */
internal fun toggleStatus(current: Set<ReviewStatus>, status: ReviewStatus): Set<ReviewStatus> =
    if (status in current) current - status else current + status

/** The words a review status is named by. */
internal fun statusLabelResource(status: ReviewStatus): Int = when (status) {
    ReviewStatus.NONE -> ViewerR.string.os_feature_viewer_impl_annotate_status_none
    ReviewStatus.ACCEPTED -> ViewerR.string.os_feature_viewer_impl_annotate_status_accepted
    ReviewStatus.REJECTED -> ViewerR.string.os_feature_viewer_impl_annotate_status_rejected
    ReviewStatus.CANCELLED -> ViewerR.string.os_feature_viewer_impl_annotate_status_cancelled
    ReviewStatus.COMPLETED -> ViewerR.string.os_feature_viewer_impl_annotate_status_completed
}

/** The words an order is named by. */
internal fun sortLabelResource(sort: ThreadSort): Int = when (sort) {
    ThreadSort.PAGE -> ViewerR.string.os_feature_viewer_impl_annotate_sort_page
    ThreadSort.AUTHOR -> ViewerR.string.os_feature_viewer_impl_annotate_sort_reviewer
    ThreadSort.STATUS -> ViewerR.string.os_feature_viewer_impl_annotate_sort_status
}

private val BAR_SHAPE = RoundedCornerShape(28.dp)
private val BAR_INSET = 12.dp
private val PANEL_MAX = 520.dp
private val THREADS_MAX_HEIGHT = 240.dp
private val ROW_MIN_HEIGHT = 58.dp
private val DOT_SIZE = 12.dp
private val TOUCH_HEIGHT = 48.dp
private val CHIP_MODIFIER = Modifier.heightIn(min = TOUCH_HEIGHT).padding(end = 6.dp)
