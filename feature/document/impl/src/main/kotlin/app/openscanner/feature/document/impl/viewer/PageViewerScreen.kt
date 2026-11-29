// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberPendingDelete
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrSelection
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.UnreadScript
import app.openscanner.feature.document.impl.DecodedPages
import app.openscanner.feature.document.impl.R
import app.openscanner.feature.document.impl.unreadScriptPackRes
import app.openscanner.feature.viewer.api.AndroidSpeaker
import app.openscanner.feature.viewer.api.ReadAloudController
import app.openscanner.feature.viewer.api.ReadAloudStatus
import app.openscanner.feature.viewer.api.ReadAloudUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A document's pages, one at a time, with the text on them (FR-OCR-005, FR-OCR-006, M1 1.8-09..11).
 *
 * A pager over the renders, each pinch-zoomable. **A long press selects the word under the finger, and each further
 * press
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
    /** Opens the reading languages in Settings, for a page in a language this phone has no reading for (round 4, O2). */
    onOpenLanguages: () -> Unit = {},
) {
    val viewModel = osAssistedViewModel<PageViewerViewModel>(
        key = "viewer-${documentId.value}",
        extras = extrasOf(documentId, startPageId, query),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = state.index) { state.pages.size }

    // The pages load after the screen opens, so the pager starts on page 0. It is moved to the start page once they are
    // here, and until then page 0 must not be reported as the page on show, or the start page is lost.
    LaunchedEffect(state.loading) { if (!state.loading) pagerState.scrollToPage(state.index) }
    LaunchedEffect(pagerState.currentPage) {
        if (!viewModel.state.value.loading) viewModel.onAction(PageViewerAction.Show(pagerState.currentPage))
    }

    // A saved correction can be taken back from the snackbar the standard undo host shows (R08c-013). The correction's serial is
    // kept across a turn of the phone, so the same correction is not offered twice.
    val editUndo = rememberPendingDelete()
    val editedMessage = stringResource(R.string.os_feature_document_impl_viewer_text_changed)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    var offeredEdit by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(state.undo?.serial) {
        val undo = state.undo ?: return@LaunchedEffect
        if (undo.serial != offeredEdit) {
            offeredEdit = undo.serial
            editUndo.offer(
                message = editedMessage,
                undoLabel = undoLabel,
                onCommit = {},
                onUndo = { viewModel.onAction(PageViewerAction.UndoEdit) },
            )
        }
    }

    fun copy(text: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("OpenScanner", text))) }
    }

    // Read aloud speaks the text the recogniser read on the page on show (G-002), with the same controller and speech engine the PDF
    // reader uses. A controller is made for one page's text and closed (its engine released) when the page or the screen changes.
    val context = LocalContext.current
    // Worked out once per page's text, not on every recomposition: a selection drag recomposes the screen many times a second.
    val pageText = remember(state.result) {
        state.result?.let { app.openscanner.engine.ocr.OcrText.of(it) }?.takeIf { it.isNotBlank() }
    }
    val doubtfulWords = remember(state.result) { state.doubtful }
    val speech = remember(pageText) {
        pageText?.let { ReadAloudController(AndroidSpeaker(context.applicationContext), listOf(it)) }
    }
    DisposableEffect(speech) {
        onDispose { speech?.close() }
    }
    val idleSpeech = remember { MutableStateFlow(ReadAloudUi()) }
    val speaking by (speech?.state ?: idleSpeech).collectAsStateWithLifecycle()

    OsScreen(
        // Pads its own bottom (see its navigationBarsPadding), so the frame does not add the bar again.
        padNavigationBar = false,
        title = stringResource(
            R.string.os_feature_document_impl_viewer_title,
            state.index + 1,
            state.pages.size.coerceAtLeast(1),
        ),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        // On a tabletop fold the pages are the top half, above the hinge, and the bar takes the bottom half. The hinge
        // is in window pixels, so the top of this area is measured in the window (FR-UX-008).
        val windowSize = LocalOsWindowSize.current
        val density = LocalDensity.current
        var areaTopPx by remember { mutableFloatStateOf(0f) }
        Box(contentModifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().onGloballyPositioned { areaTopPx = it.positionInWindow().y }) {
                var zoomed by remember { mutableStateOf(false) }
                val pagesHeight = windowSize.tabletopHingeBottomPx?.let { hinge ->
                    with(density) { (hinge - areaTopPx).coerceAtLeast(0f).toDp() }
                }
                HorizontalPager(
                    state = pagerState,
                    // Not while a word is being checked or a text is being edited: those sheets belong to the page on show.
                    userScrollEnabled = !zoomed && state.checking == null && state.editing == null,
                    // A zoomed page stays in its window: it must not draw over the header or the bar.
                    modifier = (if (pagesHeight != null) Modifier.height(pagesHeight) else Modifier.weight(1f))
                        .fillMaxWidth()
                        .clipToBounds(),
                ) { index ->
                    val page = state.pages.getOrNull(index)
                    if (page != null) {
                        ViewerPage(
                            page = page,
                            result = state.results[page.id].takeIf { index == state.index },
                            selection = state.selection.takeIf { index == state.index },
                            highlights = state.highlights[page.id].orEmpty(),
                            doubtful = doubtfulWords.takeIf { index == state.index && state.proofreading }.orEmpty(),
                            checking = state.checking.takeIf { index == state.index },
                            onPress = { x, y -> viewModel.onAction(PageViewerAction.Press(x, y)) },
                            onTap = { x, y -> viewModel.onAction(PageViewerAction.Tap(x, y)) },
                            onZoomed = { zoomed = it },
                            onHandle = { end, x, y -> viewModel.onAction(PageViewerAction.DragHandle(end, x, y)) },
                        )
                    }
                }
                // A document with no pages (its pages were taken away while it was open): there is no page to read or copy from.
                if (state.pages.isNotEmpty()) {
                    Box(
                        if (pagesHeight != null) Modifier.weight(1f).fillMaxWidth() else Modifier,
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        ViewerBar(
                            hasText = state.result?.isEmpty == false,
                            unreadScript = state.result?.unreadScript,
                            onOpenLanguages = onOpenLanguages,
                            reading = state.reading,
                            selectedText = state.selectedText,
                            pageText = pageText,
                            speaking = speaking.status.takeIf { speech != null },
                            onSpeak = {
                                when (speaking.status) {
                                    ReadAloudStatus.SPEAKING -> speech?.pause()
                                    ReadAloudStatus.PAUSED -> speech?.resume()
                                    else -> speech?.play()
                                }
                            },
                            onStopSpeaking = { speech?.stop() },
                            onCopy = ::copy,
                            onSelectAll = { viewModel.onAction(PageViewerAction.SelectAll) },
                            onClear = { viewModel.onAction(PageViewerAction.ClearSelection) },
                            onEdit = { viewModel.onAction(PageViewerAction.OpenEditor) },
                            proofreading = state.proofreading,
                            doubtfulCount = doubtfulWords.size,
                            onToggleProofreading = { viewModel.onAction(PageViewerAction.ToggleProofreading) },
                            onNextDoubtful = { viewModel.onAction(PageViewerAction.NextDoubtful) },
                        )
                    }
                }
            }
            if (!state.loading && state.pages.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_empty_title),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
            state.checkingWord?.let { word ->
                // The sheet holds the text typed into its field, so another word tapped while it is open needs a new
                // sheet; otherwise the field keeps the old word and Use writes that text over the new one.
                key(state.checking) {
                    WordSheet(
                        word = word,
                        candidates = state.candidates,
                        rereading = state.rereading,
                        onApply = { viewModel.onAction(PageViewerAction.ApplyWord(it)) },
                        canJoin = state.checking?.let { ref ->
                            state.result?.lines?.getOrNull(ref.line)?.words?.getOrNull(ref.word + 1)
                        } != null,
                        onJoin = { viewModel.onAction(PageViewerAction.JoinWithNext) },
                        onReRead = { viewModel.onAction(PageViewerAction.ReReadWord) },
                        onClose = { viewModel.onAction(PageViewerAction.CloseWord) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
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
    doubtful: List<OcrSelection.WordRef>,
    checking: OcrSelection.WordRef?,
    onPress: (Float, Float) -> Unit,
    onTap: (Float, Float) -> Unit,
    onZoomed: (Boolean) -> Unit,
    onHandle: (OcrSelection.End, Float, Float) -> Unit = { _, _, _ -> },
) {
    val path = page.renderPath ?: page.originalPath
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            DecodedPages.load(path, DECODE_EDGE) { UprightBitmap.decodeFile(path, maxEdge = DECODE_EDGE)?.asImageBitmap() }
        }
    }
    val base = bitmap
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    // Past DETAIL_ZOOM_AT the page is decoded again at a larger edge, so small print stays sharp when the person zooms in. The
    // detail is dropped when the scale comes back under the threshold or the page leaves the composition; the decode restarts (the
    // old one is cancelled) only when the page or that threshold changes, not on every pinch frame.
    val zoomedIn by remember { derivedStateOf { scale > DETAIL_ZOOM_AT } }
    val detail by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path, zoomedIn) {
        value = null
        if (!zoomedIn) return@produceState
        value = withContext(Dispatchers.IO) {
            val (width, height) = UprightBitmap.sizeOf(path) ?: return@withContext null
            // Never above the source: a source no bigger than the base decode is already as sharp as it can be.
            val edge = minOf(DETAIL_EDGE, maxOf(width, height))
            if (edge <= DECODE_EDGE) return@withContext null
            DecodedPages.load(path, edge) { UprightBitmap.decodeFile(path, maxEdge = edge)?.asImageBitmap() }
        }
    }
    val image = detail ?: base
    if (image == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val label = stringResource(R.string.os_feature_document_impl_cd_page_image)

    // Opened from a search result: zoom once onto the first word that matched, so the person lands on it rather than
    // hunting for a small outline on a whole page (M1 1.10-06). Pinching or a double tap takes over from there.
    var landedOnMatch by remember(page.id) { mutableStateOf(false) }
    LaunchedEffect(result, highlights, box) {
        if (landedOnMatch || result == null || box == IntSize.Zero) return@LaunchedEffect
        val ref = highlights.firstOrNull() ?: return@LaunchedEffect
        val word = result.lines.getOrNull(ref.line)?.words?.getOrNull(ref.word)?.takeIf { it.hasUsableBox }
            ?: return@LaunchedEffect
        val focus = matchFocus(
            box = box,
            aspect = image.width.toFloat() / image.height,
            centerX = word.corners.map { it.x }.average().toFloat(),
            centerY = word.corners.map { it.y }.average().toFloat(),
            scale = MATCH_SCALE,
        )
        scale = MATCH_SCALE
        offset = focus
        landedOnMatch = true
        onZoomed(true)
    }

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
            // A mouse or trackpad zooms with Ctrl and the wheel, about the page's centre, as a desktop viewer does
            // (FR-UX-008).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val wheel = event.changes.firstOrNull()
                        val ctrlWheel = event.type == PointerEventType.Scroll && event.keyboardModifiers.isCtrlPressed
                        if (ctrlWheel && wheel != null) {
                            scale = (scale * (1f - wheel.scrollDelta.y * WHEEL_ZOOM_STEP)).coerceIn(1f, MAX_SCALE)
                            // The same pan limits as a pinch: at 1x there is nothing to pan, and zoomed in the
                            // page stays within its own edges.
                            val limitX = (box.width * (scale - 1f)) / 2f
                            val limitY = (box.height * (scale - 1f)) / 2f
                            offset = Offset(offset.x.coerceIn(-limitX, limitX), offset.y.coerceIn(-limitY, limitY))
                            onZoomed(scale > 1f)
                            wheel.consume()
                        }
                    }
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
                        onTap = { at -> onTap(at.x / size.width, at.y / size.height) },
                    )
                },
        ) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            if (result != null && (doubtful.isNotEmpty() || checking != null)) {
                val warn = OsTheme.colors.warning
                Canvas(Modifier.fillMaxSize()) {
                    // The words the recogniser was unsure of get a dashed outline; the one being checked a solid,
                    // filled one.
                    val dashed = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                            floatArrayOf(DASH_ON.dp.toPx(), DASH_OFF.dp.toPx()),
                        ),
                    )
                    doubtful.forEach { ref -> wordPath(result, ref)?.let { drawPath(it, warn, style = dashed) } }
                    checking?.let { ref ->
                        wordPath(result, ref)?.let {
                            drawPath(it, warn.copy(alpha = FOUND_ALPHA))
                            val solid = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                            drawPath(it, warn, style = solid)
                        }
                    }
                }
            }
            if (result != null && (selection != null || highlights.isNotEmpty())) {
                val fill = OsTheme.colors.accent.copy(alpha = SELECTION_ALPHA)
                val found = OsTheme.colors.accent
                Canvas(Modifier.fillMaxSize()) {
                    // What the search matched is outlined and lightly filled; a selection is filled. Both can show at
                    // once.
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
            if (result != null && selection != null && selection.words.isNotEmpty()) {
                SelectionHandles(result, selection, onHandle)
            }
        }
    }
}

/**
 * The two handles of a selection (M1 1.8-10): one at the foot of its first word's left edge, one at its last word's right
 * edge. Dragging one moves that end of the selection to the word under it, so a person can take a phrase that is not a
 * whole word, line or block. The handle follows the finger while it moves; the selection follows the word.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.SelectionHandles(
    result: OcrPageResult,
    selection: OcrSelection.Selection,
    onHandle: (OcrSelection.End, Float, Float) -> Unit,
) {
    val words = selection.words.sortedWith(compareBy({ it.line }, { it.word }))
    val first = result.lines.getOrNull(words.first().line)?.words?.getOrNull(words.first().word) ?: return
    val last = result.lines.getOrNull(words.last().line)?.words?.getOrNull(words.last().word) ?: return
    val color = OsTheme.colors.accent
    val startLabel = stringResource(R.string.os_feature_document_impl_cd_handle_start)
    val endLabel = stringResource(R.string.os_feature_document_impl_cd_handle_end)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        listOf(
            Triple(OcrSelection.End.START, Offset(first.bounds[0], first.bounds[3]), startLabel),
            Triple(OcrSelection.End.END, Offset(last.bounds[2], last.bounds[3]), endLabel),
        ).forEach { (end, at, label) ->
            // The handle follows the finger from where it was when the drag began. The point it is given (`at`) moves as the
            // selection snaps to each word; keying the gesture on it restarted the gesture at every word and dropped the drag.
            var drag by remember(end) { mutableStateOf(Offset.Zero) }
            val currentAt by androidx.compose.runtime.rememberUpdatedState(at)
            var anchor by remember(end) { mutableStateOf<Offset?>(null) }
            val shown = anchor?.let { Offset(it.x + drag.x / width, it.y + drag.y / height) } ?: at
            val handle = with(androidx.compose.ui.platform.LocalDensity.current) { HANDLE_SIZE.dp.toPx() }
            val touch = with(androidx.compose.ui.platform.LocalDensity.current) { HANDLE_TOUCH.dp.toPx() }
            Box(
                Modifier
                    .offset {
                        // The drawn handle keeps its place (its centre is HANDLE_SIZE / 2 below the point); the touch area around
                        // it is HANDLE_TOUCH wide, the 48 dp the touch target rule asks for.
                        androidx.compose.ui.unit.IntOffset(
                            (shown.x * width - touch / 2).toInt(),
                            (shown.y * height + handle / 2 - touch / 2).toInt(),
                        )
                    }
                    .size(HANDLE_TOUCH.dp)
                    .semantics { contentDescription = label }
                    .pointerInput(end) {
                        detectDragGestures(
                            onDragStart = {
                                drag = Offset.Zero
                                anchor = currentAt
                            },
                            onDragEnd = {
                                drag = Offset.Zero
                                anchor = null
                            },
                            onDragCancel = {
                                drag = Offset.Zero
                                anchor = null
                            },
                        ) { change, delta ->
                            change.consume()
                            drag += delta
                            val from = anchor ?: currentAt
                            // The word sits above the handle's tip, so the point looked up is a little above the
                            // finger.
                            val x = (from.x * width + drag.x) / width
                            val y = (from.y * height + drag.y - handle) / height
                            onHandle(end, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                        }
                    },
            ) {
                Canvas(Modifier.matchParentSize()) {
                    drawCircle(color = color, radius = handle / 2.6f, center = center)
                }
            }
        }
    }
}

private const val HANDLE_SIZE = 28

/** The area a selection handle takes a touch in: at least 48 dp, around the drawn handle of [HANDLE_SIZE]. */
private const val HANDLE_TOUCH = 48

/**
 * The pan that puts a point of the page (as fractions of it) at the centre of the screen at [scale]. The page is
 * fitted into
 * [box] and centred, and the layer scales about the box's centre, so a point at `p` from the centre lands at `p *
 * scale + offset`;
 * the offset is held to the same limits a pinch is, so the page never slides away from an edge.
 */
internal fun matchFocus(box: IntSize, aspect: Float, centerX: Float, centerY: Float, scale: Float): Offset {
    val fitWidth = minOf(box.width.toFloat(), box.height * aspect)
    val fitHeight = fitWidth / aspect
    val px = (centerX - 0.5f) * fitWidth
    val py = (centerY - 0.5f) * fitHeight
    val limitX = box.width * (scale - 1f) / 2f
    val limitY = box.height * (scale - 1f) / 2f
    return Offset((-px * scale).coerceIn(-limitX, limitX), (-py * scale).coerceIn(-limitY, limitY))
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewerBar(
    hasText: Boolean,
    /** Set when the page is in a script the recogniser did not read (round 4, O2). */
    unreadScript: UnreadScript?,
    onOpenLanguages: () -> Unit,
    reading: Boolean,
    selectedText: String?,
    pageText: String?,
    /** The read-aloud state of this page's text, or null when the page has no text to read. */
    speaking: ReadAloudStatus?,
    onSpeak: () -> Unit,
    onStopSpeaking: () -> Unit,
    onCopy: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onEdit: () -> Unit,
    proofreading: Boolean,
    doubtfulCount: Int,
    onToggleProofreading: () -> Unit,
    onNextDoubtful: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
        when {
            reading -> Text(
                text = stringResource(R.string.os_feature_document_impl_viewer_reading),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )

            // A page in a language this phone has no reading for says so, and opens the reading languages (round 4, O2).
            !hasText && unreadScript != null -> Column {
                val pack = unreadScriptPackRes(unreadScript.script)
                Text(
                    text = if (pack == null) {
                        stringResource(R.string.os_feature_document_impl_text_unread_script)
                    } else {
                        stringResource(R.string.os_feature_document_impl_text_unread_script_named, stringResource(pack))
                    },
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                OsTextButton(text = stringResource(R.string.os_feature_document_impl_languages_label), onClick = onOpenLanguages)
            }

            !hasText -> Text(
                text = stringResource(R.string.os_feature_document_impl_viewer_no_text),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )

            else -> Column {
                // The hint has a line of its own: beside the three actions it had a finger's width and broke into four
                // lines.
                if (selectedText == null) {
                    Text(
                        text = stringResource(R.string.os_feature_document_impl_viewer_hint),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                // A flow row: each action keeps its whole label and moves to the next line when the phone is narrow. A plain row gave the
                // labels whatever width was left, and "Copy all" broke into three lines (DT2-010).
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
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
        if (hasText && !reading) {
            Row(
                Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (speaking != null) {
                    OsChip(
                        text = stringResource(
                            when (speaking) {
                                ReadAloudStatus.SPEAKING -> R.string.os_feature_document_impl_read_pause
                                ReadAloudStatus.PAUSED -> R.string.os_feature_document_impl_read_resume
                                else -> R.string.os_feature_document_impl_read_aloud
                            },
                        ),
                        selected = speaking == ReadAloudStatus.SPEAKING,
                        enabled = speaking != ReadAloudStatus.UNAVAILABLE,
                        onClick = onSpeak,
                    )
                    if (speaking == ReadAloudStatus.SPEAKING || speaking == ReadAloudStatus.PAUSED) {
                        OsTextButton(text = stringResource(R.string.os_feature_document_impl_read_stop), onClick = onStopSpeaking)
                    }
                }
                OsChip(
                    text = stringResource(R.string.os_feature_document_impl_proofread),
                    selected = proofreading,
                    onClick = onToggleProofreading,
                )
                if (proofreading) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.os_feature_document_impl_proofread_count,
                            doubtfulCount,
                            doubtfulCount,
                        ),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (doubtfulCount > 0) {
                        OsTextButton(
                            text = stringResource(R.string.os_feature_document_impl_proofread_next),
                            onClick = onNextDoubtful,
                        )
                    }
                }
            }
        }
    }
}

/**
 * One word being checked (M1 1.21-02): what the recogniser read, its other readings to tap, a field to type the right
 * one, and
 * a button to read the word again from the page. Using a reading replaces that word where it stands, and the page's
 * text is
 * kept and searched as the person left it.
 */
@Composable
internal fun WordSheet(
    word: OcrWord,
    candidates: List<String>,
    rereading: Boolean,
    onApply: (String) -> Unit,
    onReRead: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    canJoin: Boolean = false,
    onJoin: () -> Unit = {},
) {
    val field = rememberTextFieldState(word.text)
    Column(
        modifier
            .fillMaxWidth()
            .background(OsTheme.colors.surface, androidx.compose.foundation.shape.RoundedCornerShape(SHEET_RADIUS))
            .navigationBarsPadding()
            // The sheet sits at the foot of the page: with the keyboard up its field and Use would be under it (edge to edge
            // does not resize the window for the keyboard).
            .imePadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_word_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(
                R.string.os_feature_document_impl_word_read_as,
                word.text,
                stringResource(judgementRes(word.confidence)),
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(state = field, modifier = Modifier.fillMaxWidth())
        // A space typed in the field splits the word; this joins it to the next one, for a space the recogniser
        // invented.
        Text(
            text = stringResource(R.string.os_feature_document_impl_word_split_hint),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
        )
        if (canJoin) {
            OsTextButton(text = stringResource(R.string.os_feature_document_impl_word_join), onClick = onJoin)
        }
        if (candidates.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (candidate in candidates) {
                    OsChip(text = candidate, onClick = { onApply(candidate) })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OsTextButton(
                text = stringResource(
                    if (rereading) {
                        R.string.os_feature_document_impl_word_reading
                    } else {
                        R.string.os_feature_document_impl_word_reread
                    },
                ),
                onClick = onReRead,
                enabled = !rereading,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_word_use),
                onClick = { onApply(field.text.toString()) },
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onClose,
                color = OsTheme.colors.inkMuted,
            )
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
            // Save and Cancel are at the foot: the keyboard must not cover them while the text is being corrected.
            .imePadding()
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

/** The judgement a word's reading shows in place of its score: "very likely" from 90 %, otherwise "likely". */
@StringRes
private fun judgementRes(confidence: Float): Int =
    if (confidence >= VERY_LIKELY_AT) R.string.os_feature_document_impl_very_likely else R.string.os_feature_document_impl_likely

private const val VERY_LIKELY_AT = 0.9f
private const val DASH_ON = 4
private const val DASH_OFF = 3
private val SHEET_RADIUS = 24.dp
private const val DECODE_EDGE = 2000

/** The longest edge a zoomed page is decoded at (as in the pager), and the scale past which it is. */
private const val DETAIL_EDGE = 4096
private const val DETAIL_ZOOM_AT = 2f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f

/** How far one notch of the wheel zooms, as a fraction of the current scale. */
private const val WHEEL_ZOOM_STEP = 0.1f

/** How far a search result zooms in on its first match: a word of body text becomes easy to read. */
private const val MATCH_SCALE = 2.5f
private const val SELECTION_ALPHA = 0.32f
private const val FOUND_ALPHA = 0.18f
