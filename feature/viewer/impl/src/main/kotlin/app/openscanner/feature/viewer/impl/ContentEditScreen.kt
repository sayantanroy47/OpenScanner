// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.R as DesignSystemR
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.pdf.viewer.RenderedTile
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The font sizes the text tool offers, in points. */
private val TEXT_SIZE_CHOICES: List<Float> = listOf(9f, 12f, 18f, 24f)

/** A chip is a touch target of at least 48 dp, though it is drawn as a pill of its own height. */
private val CHIP_TOUCH_HEIGHT = 48.dp

/**
 * The content editor (phase 5.5, FR-PDF-012): a page of the PDF, with its lines of text and its pictures outlined. The person taps a
 * line to replace it, a picture to replace it, or a place to add text or a picture, queues the changes, and saves them together.
 * The font for new text is the Mona Sans font the design system ships.
 */
@Composable
fun ContentEditScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<ContentEditViewModel>(
        key = "pdf-content-edit-${documentId.value}",
        extras = ContentEditViewModel.documentIdExtras(documentId),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fontBytes by produceState<ByteArray?>(initialValue = null) {
        value = withContext(Dispatchers.IO) {
            context.resources.openRawResource(DesignSystemR.font.mona_sans_variable).use { it.readBytes() }
        }
    }
    // The photo picker: the system's own picker, so the app never reads the library. A cancelled pick changes nothing.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val picture = withContext(Dispatchers.IO) { decodePicture(context.contentResolver, uri) }
                viewModel.onAction(if (picture != null) ContentEditAction.PickImage(picture) else ContentEditAction.PictureUnreadable)
            }
        }
    }
    // Changes waiting to be saved are asked about before they go: a back press (or the close button) dropped them without a word.
    // Typed text not yet added to the changes counts too (DT5-A5-03).
    var confirmLeave by remember { mutableStateOf(false) }
    val unsaved = state.unsavedCount
    val leave: () -> Unit = {
        if (unsaved > 0) {
            confirmLeave = true
        } else {
            onBack()
        }
    }
    BackHandler(enabled = unsaved > 0) { confirmLeave = true }
    if (confirmLeave) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_viewer_impl_content_edit_discard_title),
            consequence = pluralStringResource(
                R.plurals.os_feature_viewer_impl_content_edit_discard_message,
                unsaved,
                unsaved,
            ),
            confirmLabel = stringResource(R.string.os_feature_viewer_impl_content_edit_discard),
            keepLabel = stringResource(R.string.os_feature_viewer_impl_content_edit_keep_editing),
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }

    OsScreen(
        title = stringResource(R.string.os_feature_viewer_impl_content_edit_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        onBack = leave,
    ) { contentModifier ->
        BoxWithConstraints(contentModifier.fillMaxSize()) {
            // A phone on its side (or a wide tablet) has no height for the page above the bar: Save, Undo and the message alone took all
            // of it, and the page and the kinds of change were not shown at all (DT6-A5c). There the page and the bar sit side by side.
            val sideBySide = maxWidth >= SIDE_BY_SIDE_MIN_WIDTH && maxWidth > maxHeight
            // The bar's own controls scroll inside this share of the height, so at 200 % text or with the keyboard up the bar never
            // takes the whole screen and the page stays in sight.
            val barControlsMax = maxHeight * BAR_CONTROLS_SHARE
            val pagePart: @Composable (Modifier, Float) -> Unit = { partModifier, pageShare ->
                BoxWithConstraints(partModifier) {
                    // Upright, the page is never taller than the part of the screen it scrolls in, so there is always room beside or
                    // around it to scroll by: in the redaction mode a drag on the page draws a box and does not scroll. Side by side the
                    // part is short, so the page may be taller than it; its width then leaves room beside it to scroll by.
                    val pageMax = maxHeight * pageShare
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        when (state.status) {
                            ContentEditStatus.LOADING -> ContentIntro(stringResource(R.string.os_feature_viewer_impl_content_edit_busy))

                            ContentEditStatus.PASSWORD_REQUIRED, ContentEditStatus.WRONG_PASSWORD -> ContentPasswordGate(
                                status = state.status,
                                onOpen = { viewModel.onAction(ContentEditAction.Unlock(it)) },
                            )

                            ContentEditStatus.FAILED -> ContentErrorLine(reasonKey = state.errorKey.orEmpty())

                            ContentEditStatus.READY -> ContentEditBody(state = state, pageMaxHeight = pageMax, onAction = viewModel::onAction)
                        }
                    }
                }
            }
            // The kinds of change, the chosen kind's own controls (the text field, Choose picture) and Save stay at the bottom,
            // outside the page's scrolling part. They used to follow the page inside it: a page fills the screen, and in the redaction
            // mode a drag on the page draws a box and does not scroll, so Save could not be reached (DT4-C8); and the text field of Add
            // text sat below the page, out of sight, so a tap on the page seemed to do nothing (DT5-A5-03).
            val barPart: @Composable (Modifier, Boolean) -> Unit = { partModifier, wholeBarScrolls ->
                if (state.status == ContentEditStatus.READY) {
                    ContentEditBar(
                        state = state,
                        fontBytes = fontBytes,
                        controlsMaxHeight = barControlsMax,
                        onAction = viewModel::onAction,
                        onPickPicture = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = partModifier,
                        wholeBarScrolls = wholeBarScrolls,
                    )
                }
            }
            if (sideBySide) {
                Row(Modifier.fillMaxSize()) {
                    pagePart(Modifier.weight(PAGE_SIDE_WEIGHT).fillMaxHeight(), PAGE_SIDE_SHARE)
                    barPart(Modifier.weight(BAR_SIDE_WEIGHT).fillMaxHeight(), true)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    pagePart(Modifier.weight(1f).fillMaxWidth(), PAGE_VIEWPORT_SHARE)
                    barPart(Modifier.fillMaxWidth(), false)
                }
            }
        }
    }
}

/** From this width, a body wider than it is tall shows the page and the bar side by side. A phone held upright is narrower. */
private val SIDE_BY_SIDE_MIN_WIDTH = 560.dp

/** How the width is shared side by side: the page's part and the bar's part. */
private const val PAGE_SIDE_WEIGHT = 0.52f
private const val BAR_SIDE_WEIGHT = 0.48f

/** Side by side, the page may be this many times as tall as its short part; it scrolls, with room beside it to scroll by. */
private const val PAGE_SIDE_SHARE = 2f

/** The share of the screen's body the bar's scrolling controls may take; Save under them is always shown. */
private const val BAR_CONTROLS_SHARE = 0.4f

/** The share of its scrolling part the page may take at most, so the part can always be scrolled from outside the page. */
private const val PAGE_VIEWPORT_SHARE = 0.85f

/**
 * The bar under the page: the kinds of change, the hint and controls of the chosen kind, the messages, Save (which asks first when a
 * redaction is waiting) and Undo of the last save. The upper part scrolls inside [controlsMaxHeight]; Save stays shown under it.
 * Beside the page (see wholeBarScrolls) the bar scrolls as one.
 */
@Composable
private fun ContentEditBar(
    state: ContentEditUiState,
    fontBytes: ByteArray?,
    controlsMaxHeight: Dp,
    onAction: (ContentEditAction) -> Unit,
    onPickPicture: () -> Unit,
    modifier: Modifier = Modifier,
    /** True beside the page (a phone on its side): the whole bar scrolls as one, Save included, as there is no height to pin it in. */
    wholeBarScrolls: Boolean = false,
) {
    val locked = state.busy
    // Removing what is under a redaction box is not undone by a later edit, so the save asks first (A4b-014).
    var confirmRedaction by rememberSaveable { mutableStateOf(false) }
    val redacting = state.queued.any { it is PendingEdit.Redact }
    val confirming = confirmRedaction && redacting
    Column(if (wholeBarScrolls) modifier.verticalScroll(rememberScrollState()) else modifier) {
        val controls = if (wholeBarScrolls) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.fillMaxWidth().heightIn(max = controlsMaxHeight).verticalScroll(rememberScrollState())
        }
        Column(controls) {
            ModeChips(mode = state.mode, enabled = !locked, onMode = { onAction(ContentEditAction.SetMode(it)) })
            ContentIntro(stringResource(modeHintRes(state.mode)))
            ModePanel(state = state, enabled = !locked, onAction = onAction, onPickPicture = onPickPicture)
        }
        ContentEditMessages(state)
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 8.dp)) {
            if (confirming) {
                // The question takes the place of Save and Undo, so the bar stays short enough for a small screen and large text.
                Text(
                    text = stringResource(R.string.os_feature_viewer_impl_content_edit_redact_confirm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.fillMaxWidth(),
                )
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_viewer_impl_content_edit_redact_remove),
                    onClick = {
                        confirmRedaction = false
                        fontBytes?.let { onAction(ContentEditAction.Save(it)) }
                    },
                    enabled = !locked && fontBytes != null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_viewer_impl_content_edit_redact_keep),
                    onClick = { confirmRedaction = false },
                    enabled = !locked,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_viewer_impl_content_edit_save),
                    onClick = {
                        if (redacting) confirmRedaction = true else fontBytes?.let { onAction(ContentEditAction.Save(it)) }
                    },
                    // Typed text not yet added to the changes is saved with them (DT5-A5-03).
                    enabled = !locked && (state.queued.isNotEmpty() || state.hasDraft) && fontBytes != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.canUndo) {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_viewer_impl_content_edit_undo),
                        onClick = { onAction(ContentEditAction.Undo) },
                        enabled = !locked,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContentEditBody(
    state: ContentEditUiState,
    pageMaxHeight: Dp,
    onAction: (ContentEditAction) -> Unit,
) {
    val locked = state.busy
    ContentIntro(stringResource(R.string.os_feature_viewer_impl_content_edit_intro))
    PageSwitcher(state = state, enabled = !locked && !state.pageLoading, onShow = { onAction(ContentEditAction.ShowPage(it)) })
    PageCanvas(
        state = state,
        maxHeight = pageMaxHeight,
        onTap = { x, y -> onAction(ContentEditAction.Tap(x, y)) },
        onRedact = { left, top, right, bottom -> onAction(ContentEditAction.DrawRedaction(left, top, right, bottom)) },
    )
    AccessibleTargets(state = state, enabled = !locked, onAction = onAction)
    QueueList(state = state, enabled = !locked, onAction = onAction)
}

/** What the last save or the reopened draft has to say, shown beside Save so it is seen where the tap was made. */
@Composable
private fun ContentEditMessages(state: ContentEditUiState) {
    if (state.applied) {
        ContentIntro(stringResource(R.string.os_feature_viewer_impl_content_edit_saved))
    }
    if (state.restoredNotKept > 0) {
        ContentErrorLine(
            text = pluralStringResource(
                R.plurals.os_feature_viewer_impl_content_edit_restore_dropped,
                state.restoredNotKept,
                state.restoredNotKept,
            ),
        )
    }
    state.missingGlyph?.let { character ->
        ContentErrorLine(text = stringResource(R.string.os_feature_viewer_impl_content_edit_missing_glyph, character))
    }
    state.errorKey?.let { ContentErrorLine(reasonKey = it) }
}

@Composable
private fun PageSwitcher(state: ContentEditUiState, enabled: Boolean, onShow: (Int) -> Unit) {
    if (state.pageCount <= 0) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsTextButton(
            text = stringResource(R.string.os_feature_viewer_impl_content_edit_previous),
            onClick = { onShow(state.pageIndex - 1) },
            enabled = enabled && state.pageIndex > 0,
        )
        Text(
            text = stringResource(R.string.os_feature_viewer_impl_content_edit_page_of, state.pageIndex + 1, state.pageCount),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_viewer_impl_content_edit_next),
            onClick = { onShow(state.pageIndex + 1) },
            enabled = enabled && state.pageIndex + 1 < state.pageCount,
        )
    }
}

/**
 * The page's lines (edit text) or pictures (replace picture) as rows, so a screen reader can choose one without a touch on the page
 * (A7d-021). A row makes the same choice the page does for a tap at the middle of its box.
 */
@Composable
private fun AccessibleTargets(state: ContentEditUiState, enabled: Boolean, onAction: (ContentEditAction) -> Unit) {
    when (state.mode) {
        ContentEditMode.EDIT_TEXT -> state.lines.forEachIndexed { index, line ->
            OsListRow(
                title = stringResource(R.string.os_feature_viewer_impl_content_edit_line_row, index + 1, line.text),
                onClick = if (enabled) {
                    { onAction(ContentEditAction.Tap((line.left + line.right) / 2f, (line.top + line.bottom) / 2f)) }
                } else {
                    null
                },
            )
        }
        ContentEditMode.REPLACE_IMAGE -> state.images
            .filter { it.displayWidthPt > 0f && it.displayHeightPt > 0f }
            .forEachIndexed { index, image ->
                OsListRow(
                    title = stringResource(R.string.os_feature_viewer_impl_content_edit_picture_row, index + 1),
                    onClick = if (enabled) {
                        {
                            onAction(
                                ContentEditAction.Tap(
                                    image.leftPt + image.displayWidthPt / 2f,
                                    image.topPt + image.displayHeightPt / 2f,
                                ),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        ContentEditMode.ADD_TEXT, ContentEditMode.ADD_IMAGE, ContentEditMode.REDACT -> Unit
    }
}

/** The page as drawn, with its text lines and pictures outlined and the chosen ones filled. A tap is reported in page points. */
@Composable
private fun PageCanvas(
    state: ContentEditUiState,
    maxHeight: Dp,
    onTap: (Float, Float) -> Unit,
    onRedact: (Float, Float, Float, Float) -> Unit,
) {
    val pageWidth = state.pageWidthPt
    val pageHeight = state.pageHeightPt
    if (pageWidth <= 0f || pageHeight <= 0f) return
    val tile: RenderedTile? = state.page
    // The page is made off the composition: a full page is a large bitmap, and making it while composing stalls the screen.
    // The value is read once per composition, not through a delegate: the dispose below must recycle the bitmap it was made for.
    val drawn: Pair<RenderedTile, ImageBitmap>? = produceState<Pair<RenderedTile, ImageBitmap>?>(initialValue = null, tile) {
        value = tile?.let { it to withContext(Dispatchers.Default) { it.toImageBitmap() } }
    }.value
    // The picture is shown only for the page the overlay is for. While the next page is made, the old picture would otherwise sit under
    // the new page's lines and pictures.
    val bitmap: ImageBitmap? = drawn?.takeIf { it.first === tile }?.second
    // The pixels of a page that is left are held by its bitmap, so that bitmap is recycled rather than left to the collector.
    DisposableEffect(drawn) {
        onDispose { drawn?.second?.asAndroidBitmap()?.recycle() }
    }
    var widthPx by remember { mutableIntStateOf(0) }
    // The box being dragged in redact mode, in pixels of the page picture; null when no drag is under way (A4b-014).
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragNow by remember { mutableStateOf<Offset?>(null) }
    val accent = OsTheme.colors.accent
    val ink = OsTheme.colors.ink
    val description = stringResource(R.string.os_feature_viewer_impl_content_edit_page_cd, state.pageIndex + 1)
    // The page is brought fully into sight when a place, a line or a picture is chosen, and again when the keyboard or the bar takes
    // height away, so the marker of Add text stays visible above the text field (DT5-A5-03).
    val inSight = remember { BringIntoViewRequester() }
    val chosen = state.placeX != null || state.selectedLine != null || state.selectedImage != null
    LaunchedEffect(state.placeX, state.placeY, state.selectedLine, state.selectedImage, maxHeight) {
        if (chosen) inSight.bringIntoView()
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .heightIn(max = maxHeight)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .aspectRatio(pageWidth / pageHeight)
            .bringIntoViewRequester(inSight)
            .onSizeChanged { widthPx = it.width }
            .pointerInput(pageWidth, pageHeight) {
                detectTapGestures { offset ->
                    val scale = widthPx.toFloat() / pageWidth
                    if (scale > 0f) onTap(offset.x / scale, offset.y / scale)
                }
            }
            .then(
                if (state.mode == ContentEditMode.REDACT) {
                    Modifier.pointerInput(pageWidth, pageHeight) {
                        awaitEachGesture {
                            // The box starts where the finger went down, not where the drag was recognised past the touch slop: the
                            // box used to begin a few points late, and the letters the finger started on stayed (DT5-A5-02).
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var started: PointerInputChange?
                            do {
                                started = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            } while (started != null && !started.isConsumed)
                            if (started == null) return@awaitEachGesture
                            dragStart = down.position
                            dragNow = started.position
                            // The box being drawn is cleared however the drag ends, also when a change of mode cancels it.
                            try {
                                val ended = drag(started.id) { change ->
                                    change.consume()
                                    dragNow = change.position
                                }
                                val start = dragStart
                                val end = dragNow
                                val scale = widthPx.toFloat() / pageWidth
                                if (ended && start != null && end != null && scale > 0f) {
                                    onRedact(
                                        minOf(start.x, end.x) / scale,
                                        minOf(start.y, end.y) / scale,
                                        maxOf(start.x, end.x) / scale,
                                        maxOf(start.y, end.y) / scale,
                                    )
                                }
                            } finally {
                                dragStart = null
                                dragNow = null
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = description, modifier = Modifier.fillMaxSize())
        }
        Canvas(Modifier.fillMaxSize()) {
            drawPageOverlay(state = state, accent = accent, ink = ink, pageWidthPt = pageWidth, dragStart = dragStart, dragNow = dragNow)
        }
    }
}

private fun DrawScope.drawPageOverlay(
    state: ContentEditUiState,
    accent: Color,
    ink: Color,
    pageWidthPt: Float,
    dragStart: Offset?,
    dragNow: Offset?,
) {
    val scale = size.width / pageWidthPt
    val strokeWidth = 1.dp.toPx()
    // A redaction is drawn as the black box it will leave, so the person sees what goes before they save (A4b-014).
    state.queued.forEach { edit ->
        if (edit is PendingEdit.Redact && edit.pageIndex == state.pageIndex) {
            drawRect(
                color = Color.Black,
                topLeft = Offset(edit.left * scale, edit.top * scale),
                size = Size((edit.right - edit.left) * scale, (edit.bottom - edit.top) * scale),
            )
        }
    }
    val a = dragStart
    val b = dragNow
    if (a != null && b != null) {
        drawRect(
            color = accent.copy(alpha = 0.35f),
            topLeft = Offset(minOf(a.x, b.x), minOf(a.y, b.y)),
            size = Size(maxOf(a.x, b.x) - minOf(a.x, b.x), maxOf(a.y, b.y) - minOf(a.y, b.y)),
        )
    }
    state.lines.forEachIndexed { index, line ->
        val topLeft = Offset(line.left * scale, line.top * scale)
        val box = Size((line.right - line.left) * scale, (line.bottom - line.top) * scale)
        if (index == state.selectedLine) {
            drawRect(color = accent.copy(alpha = 0.22f), topLeft = topLeft, size = box)
            drawRect(color = accent, topLeft = topLeft, size = box, style = Stroke(width = 2.dp.toPx()))
        } else {
            drawRect(color = ink.copy(alpha = 0.22f), topLeft = topLeft, size = box, style = Stroke(width = strokeWidth))
        }
    }
    state.images.forEach { image ->
        val topLeft = Offset(image.leftPt * scale, image.topPt * scale)
        val box = Size(image.displayWidthPt * scale, image.displayHeightPt * scale)
        if (image.resourceName == state.selectedImage) {
            drawRect(color = accent.copy(alpha = 0.22f), topLeft = topLeft, size = box)
            drawRect(color = accent, topLeft = topLeft, size = box, style = Stroke(width = 2.dp.toPx()))
        } else {
            drawRect(color = accent.copy(alpha = 0.6f), topLeft = topLeft, size = box, style = Stroke(width = strokeWidth))
        }
    }
    val x = state.placeX
    val y = state.placeY
    if (x != null && y != null) {
        drawCircle(color = accent, radius = 6.dp.toPx(), center = Offset(x * scale, y * scale))
    }
}

@Composable
private fun ModeChips(mode: ContentEditMode, enabled: Boolean, onMode: (ContentEditMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ContentEditMode.entries.forEach { candidate ->
            OsChip(
                text = stringResource(modeLabelRes(candidate)),
                onClick = { onMode(candidate) },
                selected = mode == candidate,
                enabled = enabled,
                modifier = Modifier.heightIn(min = CHIP_TOUCH_HEIGHT),
            )
        }
    }
}

@Composable
private fun ModePanel(
    state: ContentEditUiState,
    enabled: Boolean,
    onAction: (ContentEditAction) -> Unit,
    onPickPicture: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        when (state.mode) {
            // The field comes once the place is chosen, focused with the keyboard up, so the text is typed straight after the tap.
            ContentEditMode.ADD_TEXT -> if (state.placeX != null && state.placeY != null) {
                TextDraft(state = state, enabled = enabled, focusKey = state.placeX to state.placeY, onAction = onAction)
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TEXT_SIZE_CHOICES.forEach { sizePt ->
                        OsChip(
                            text = stringResource(R.string.os_feature_viewer_impl_content_edit_size_chip, sizePt.roundToInt()),
                            onClick = { onAction(ContentEditAction.SetDraftSize(sizePt)) },
                            selected = state.draftSizePt == sizePt,
                            enabled = enabled,
                            modifier = Modifier.heightIn(min = CHIP_TOUCH_HEIGHT),
                        )
                    }
                }
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_viewer_impl_content_edit_queue),
                    onClick = { onAction(ContentEditAction.QueueText) },
                    enabled = enabled && state.draftText.isNotBlank() && state.placeX != null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }

            ContentEditMode.EDIT_TEXT -> {
                if (state.selectedLine != null) {
                    TextDraft(state = state, enabled = enabled, focusKey = state.selectedLine, onAction = onAction)
                    Text(
                        text = stringResource(R.string.os_feature_viewer_impl_content_edit_run_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = OsTheme.colors.inkMuted,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_viewer_impl_content_edit_queue),
                        onClick = { onAction(ContentEditAction.QueueText) },
                        enabled = enabled && state.draftText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }

            ContentEditMode.ADD_IMAGE -> OsPrimaryButton(
                text = stringResource(R.string.os_feature_viewer_impl_content_edit_choose_picture),
                onClick = onPickPicture,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )

            ContentEditMode.REDACT -> Text(
                text = stringResource(
                    R.string.os_feature_viewer_impl_content_edit_redact_count,
                    state.queued.count { it is PendingEdit.Redact },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )

            ContentEditMode.REPLACE_IMAGE -> {
                if (state.selectedImage != null) {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_viewer_impl_content_edit_choose_picture),
                        onClick = onPickPicture,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * The text field of Add text and Edit text. Each new [focusKey] (a new place, another line) focuses it and raises the keyboard; the
 * bar's scrolling part then brings the focused field into sight.
 */
@Composable
private fun TextDraft(state: ContentEditUiState, enabled: Boolean, focusKey: Any?, onAction: (ContentEditAction) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusKey) {
        if (enabled) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    OsTextField(
        value = state.draftText,
        onValueChange = { onAction(ContentEditAction.SetDraftText(it)) },
        label = stringResource(R.string.os_feature_viewer_impl_content_edit_text_label),
        enabled = enabled,
        singleLine = false,
        modifier = Modifier.focusRequester(focus),
    )
}

@Composable
private fun QueueList(state: ContentEditUiState, enabled: Boolean, onAction: (ContentEditAction) -> Unit) {
    if (state.queued.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_viewer_impl_content_edit_queued_title, state.queued.size),
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        state.queued.forEachIndexed { index, edit ->
            val title = queuedTitle(edit)
            // TalkBack names the edit it removes, since every row's button reads "Remove" otherwise (A7d-022).
            val removeName = stringResource(R.string.os_feature_viewer_impl_content_edit_remove_named, title)
            OsListRow(
                title = title,
                trailing = {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_viewer_impl_content_edit_remove),
                        onClick = { onAction(ContentEditAction.RemoveQueued(index)) },
                        enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = removeName },
                    )
                },
            )
        }
    }
}

@Composable
private fun queuedTitle(edit: PendingEdit): String = when (edit) {
    is PendingEdit.AddText -> stringResource(R.string.os_feature_viewer_impl_content_edit_queued_text, edit.pageIndex + 1, edit.text)
    is PendingEdit.ReplaceRun -> stringResource(R.string.os_feature_viewer_impl_content_edit_queued_run, edit.pageIndex + 1)
    is PendingEdit.AddImage -> stringResource(R.string.os_feature_viewer_impl_content_edit_queued_image, edit.pageIndex + 1)
    is PendingEdit.ReplaceImage -> stringResource(R.string.os_feature_viewer_impl_content_edit_queued_replace, edit.pageIndex + 1)
    is PendingEdit.Redact -> stringResource(R.string.os_feature_viewer_impl_content_edit_queued_redact, edit.pageIndex + 1)
}

@Composable
private fun ContentPasswordGate(status: ContentEditStatus, onOpen: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    val title = stringResource(R.string.os_feature_viewer_impl_content_edit_password_title)
    // The password is cleared as it is sent, so it is not kept on the screen once the file has been tried with it.
    val open = {
        onOpen(password)
        password = ""
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = OsTheme.colors.ink,
        )
        if (status == ContentEditStatus.WRONG_PASSWORD) {
            Text(
                text = stringResource(R.string.os_feature_viewer_impl_content_edit_password_wrong),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        BasicTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            visualTransformation = PasswordVisualTransformation(),
            // The field has no label of its own, so TalkBack is given the title as its name; the keyboard's Done opens the file as the button does.
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) open() }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .semantics { contentDescription = title }
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_viewer_impl_content_edit_password_open),
            onClick = open,
            enabled = password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun ContentIntro(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

/** A failure in the error colour: the domain's reason key, or a line of text the screen already has. */
@Composable
private fun ContentErrorLine(reasonKey: String? = null, text: String? = null) {
    Text(
        text = text ?: stringResource(contentEditErrorRes(reasonKey.orEmpty())),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

private fun modeLabelRes(mode: ContentEditMode): Int = when (mode) {
    ContentEditMode.ADD_TEXT -> R.string.os_feature_viewer_impl_content_edit_mode_add_text
    ContentEditMode.EDIT_TEXT -> R.string.os_feature_viewer_impl_content_edit_mode_edit_text
    ContentEditMode.ADD_IMAGE -> R.string.os_feature_viewer_impl_content_edit_mode_add_image
    ContentEditMode.REPLACE_IMAGE -> R.string.os_feature_viewer_impl_content_edit_mode_replace_image
    ContentEditMode.REDACT -> R.string.os_feature_viewer_impl_content_edit_mode_redact
}

private fun modeHintRes(mode: ContentEditMode): Int = when (mode) {
    ContentEditMode.ADD_TEXT -> R.string.os_feature_viewer_impl_content_edit_hint_add_text
    ContentEditMode.EDIT_TEXT -> R.string.os_feature_viewer_impl_content_edit_hint_edit_text
    ContentEditMode.ADD_IMAGE -> R.string.os_feature_viewer_impl_content_edit_hint_add_image
    ContentEditMode.REPLACE_IMAGE -> R.string.os_feature_viewer_impl_content_edit_hint_replace_image
    ContentEditMode.REDACT -> R.string.os_feature_viewer_impl_content_edit_hint_redact
}

/** The string for a reason the domain gives. An unknown key reads as a failure, so a new reason still says something. */
internal fun contentEditErrorRes(reasonKey: String): Int = when (reasonKey) {
    "pdf_missing" -> R.string.os_feature_viewer_impl_content_edit_error_missing
    "pdf_needs_copy" -> R.string.os_feature_viewer_impl_content_edit_error_needs_copy
    "pdf_unreadable" -> R.string.os_feature_viewer_impl_content_edit_error_unreadable
    "pdf_password_required" -> R.string.os_feature_viewer_impl_content_edit_error_password_required
    "pdf_wrong_password" -> R.string.os_feature_viewer_impl_content_edit_password_wrong
    "pdf_edit_invalid" -> R.string.os_feature_viewer_impl_content_edit_error_invalid
    "pdf_snapshot_failed" -> R.string.os_feature_viewer_impl_content_edit_error_snapshot
    "pdf_write_failed" -> R.string.os_feature_viewer_impl_content_edit_error_write
    "pdf_restore_failed" -> R.string.os_feature_viewer_impl_content_edit_error_restore
    "pdf_edit_encrypted_rewrite" -> R.string.os_feature_viewer_impl_content_edit_error_encrypted
    ContentEditViewModel.REASON_NO_POINT -> R.string.os_feature_viewer_impl_content_edit_error_no_point
    ContentEditViewModel.REASON_EMPTY_TEXT -> R.string.os_feature_viewer_impl_content_edit_error_empty_text
    ContentEditViewModel.REASON_NO_TARGET -> R.string.os_feature_viewer_impl_content_edit_error_no_target
    ContentEditViewModel.REASON_NO_ROOM -> R.string.os_feature_viewer_impl_content_edit_error_no_room
    ContentEditViewModel.REASON_PICTURE -> R.string.os_feature_viewer_impl_content_edit_error_picture
    else -> R.string.os_feature_viewer_impl_content_edit_error_generic
}

/** The page's pixels as a bitmap the screen draws. The tile is over white paper, four bytes a pixel, rows from the top. */
private fun RenderedTile.toImageBitmap(): ImageBitmap =
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        it.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
    }.asImageBitmap()
