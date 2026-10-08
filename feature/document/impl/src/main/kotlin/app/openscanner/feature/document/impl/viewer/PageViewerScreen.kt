// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrSelection
import app.openscanner.feature.document.impl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A document's pages, one at a time, with the text on them (FR-OCR-005, FR-OCR-006, M1 1.8-09..11).
 *
 * A pager over the renders, each pinch-zoomable. **A long press selects the word under the finger, and each further press
 * at the same place widens it - line, block, page**; the selection is drawn over the page and copied from a bar at the
 * bottom. The page's text can also be opened as plain text and corrected; saving re-indexes it, so a corrected word is
 * findable straight away.
 *
 * Words are drawn only where the recogniser (or an edit that kept the lines) put them: a page whose text was edited so
 * that its lines no longer match has text but no boxes, and the screen says nothing is selectable rather than drawing
 * boxes in the wrong places.
 */
@Composable
fun PageViewerScreen(
    documentId: DocumentId,
    startPageId: PageId?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    query: String = "",
) {
    val viewModel = osAssistedViewModel<PageViewerViewModel>(
        key = "viewer-${documentId.value}",
        extras = extrasOf(documentId, startPageId, query),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = state.index) { state.pages.size }

    LaunchedEffect(pagerState.currentPage) { viewModel.onAction(PageViewerAction.Show(pagerState.currentPage)) }

    fun copy(text: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("OpenScanner", text))) }
    }

    OsScreen(
        title = stringResource(
            R.string.os_feature_document_impl_viewer_title,
            state.index + 1,
            state.pages.size.coerceAtLeast(1),
        ),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Box(contentModifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                var zoomed by remember { mutableStateOf(false) }
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !zoomed,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { index ->
                    val page = state.pages.getOrNull(index)
                    if (page != null) {
                        ViewerPage(
                            page = page,
                            result = state.results[page.id].takeIf { index == state.index },
                            selection = state.selection.takeIf { index == state.index },
                            highlights = state.highlights[page.id].orEmpty(),
                            onPress = { x, y -> viewModel.onAction(PageViewerAction.Press(x, y)) },
                            onZoomed = { zoomed = it },
                        )
                    }
                }
                ViewerBar(
                    hasText = state.result?.isEmpty == false,
                    reading = state.reading,
                    selectedText = state.selectedText,
                    pageText = state.result?.let { app.openscanner.engine.ocr.OcrText.of(it) },
                    onCopy = ::copy,
                    onSelectAll = { viewModel.onAction(PageViewerAction.SelectAll) },
                    onClear = { viewModel.onAction(PageViewerAction.ClearSelection) },
                    onEdit = { viewModel.onAction(PageViewerAction.OpenEditor) },
                )
            }
            state.editing?.let { text ->
                TextEditor(
                    initial = text,
                    onSave = { viewModel.onAction(PageViewerAction.SaveText(it)) },
                    onCancel = { viewModel.onAction(PageViewerAction.CloseEditor) },
                )
            }
        }
    }
}

/** One page: its picture, pinch-zoomable, with the selection drawn over it. */
@Composable
private fun ViewerPage(
    page: Page,
    result: OcrPageResult?,
    selection: OcrSelection.Selection?,
    highlights: List<OcrSelection.WordRef>,
    onPress: (Float, Float) -> Unit,
    onZoomed: (Boolean) -> Unit,
) {
    val path = page.renderPath ?: page.originalPath
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            UprightBitmap.decodeFile(path, maxEdge = DECODE_EDGE)?.asImageBitmap()
        }
    }
    val image = bitmap
    if (image == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val label = stringResource(R.string.os_feature_document_impl_cd_page_image)

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(Unit) {
                // Pinch and pan are taken only with two fingers or once zoomed, so a one-finger swipe at normal size
                // still turns the page of the pager.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multi = event.changes.size > 1
                        if (multi || scale > 1f) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            scale = (scale * zoom).coerceIn(1f, MAX_SCALE)
                            val limitX = (box.width * (scale - 1f)) / 2f
                            val limitY = (box.height * (scale - 1f)) / 2f
                            offset = Offset(
                                (offset.x + pan.x).coerceIn(-limitX, limitX),
                                (offset.y + pan.y).coerceIn(-limitY, limitY),
                            )
                            onZoomed(scale > 1f)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .aspectRatio(image.width.toFloat() / image.height)
                .semantics { contentDescription = label }
                .pointerInput(result) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1f) 1f else DOUBLE_TAP_SCALE
                            offset = Offset.Zero
                            onZoomed(scale > 1f)
                        },
                        onLongPress = { at -> onPress(at.x / size.width, at.y / size.height) },
                    )
                },
        ) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            if (result != null && (selection != null || highlights.isNotEmpty())) {
                val fill = OsTheme.colors.accent.copy(alpha = SELECTION_ALPHA)
                val found = OsTheme.colors.accent
                Canvas(Modifier.fillMaxSize()) {
                    // What the search matched is outlined and lightly filled; a selection is filled. Both can show at once.
                    highlights.forEach { ref ->
                        val path = wordPath(result, ref) ?: return@forEach
                        drawPath(path, found.copy(alpha = FOUND_ALPHA))
                        val outline = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                        drawPath(path, found, style = outline)
                    }
                    selection?.words?.forEach { ref ->
                        wordPath(result, ref)?.let { drawPath(it, fill) }
                    }
                }
            }
        }
    }
}

/** The outline of one word, in the canvas's own pixels; null for a word with no usable box. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.wordPath(
    result: OcrPageResult,
    ref: OcrSelection.WordRef,
): Path? {
    val word = result.lines.getOrNull(ref.line)?.words?.getOrNull(ref.word) ?: return null
    if (!word.hasUsableBox) return null
    return Path().apply {
        word.corners.forEachIndexed { i, p ->
            if (i == 0) moveTo(p.x * size.width, p.y * size.height) else lineTo(p.x * size.width, p.y * size.height)
        }
        close()
    }
}

/** Copy, select all, edit: what can be done with the text of the page on screen. */
@Composable
private fun ViewerBar(
    hasText: Boolean,
    reading: Boolean,
    selectedText: String?,
    pageText: String?,
    onCopy: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onEdit: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
        when {
            reading -> Text(
                text = stringResource(R.string.os_feature_document_impl_viewer_reading),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )

            !hasText -> Text(
                text = stringResource(R.string.os_feature_document_impl_viewer_no_text),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )

            else -> Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectedText != null) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_document_impl_viewer_copy),
                        onClick = { onCopy(selectedText) },
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_document_impl_viewer_clear),
                        onClick = onClear,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.os_feature_document_impl_viewer_hint),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
                OsTextButton(
                    text = stringResource(R.string.os_feature_document_impl_viewer_select_all),
                    onClick = onSelectAll,
                )
                pageText?.let {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_document_impl_viewer_copy_all),
                        onClick = { onCopy(it) },
                    )
                }
                OsTextButton(text = stringResource(R.string.os_feature_document_impl_viewer_edit), onClick = onEdit)
            }
        }
    }
}

/** The page's text as plain text to read and correct. */
@Composable
private fun TextEditor(initial: String, onSave: (String) -> Unit, onCancel: () -> Unit) {
    val state = rememberTextFieldState(initial)
    Column(
        Modifier
            .fillMaxSize()
            .background(OsTheme.colors.paper)
            .navigationBarsPadding()
            .padding(20.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_viewer_editor_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        OutlinedTextField(
            state = state,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_viewer_save),
                onClick = { onSave(state.text.toString()) },
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onCancel,
                color = OsTheme.colors.inkMuted,
            )
        }
    }
}

private fun extrasOf(
    documentId: DocumentId,
    startPageId: PageId?,
    query: String,
): androidx.lifecycle.viewmodel.CreationExtras =
    androidx.lifecycle.viewmodel.MutableCreationExtras().apply {
        set(PageViewerViewModel.DOCUMENT_ID, documentId)
        if (startPageId != null) set(PageViewerViewModel.START_PAGE_ID, startPageId)
        set(PageViewerViewModel.QUERY, query)
    }

private const val DECODE_EDGE = 2000
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val SELECTION_ALPHA = 0.32f
private const val FOUND_ALPHA = 0.18f
