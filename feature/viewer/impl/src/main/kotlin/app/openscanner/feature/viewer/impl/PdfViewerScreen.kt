// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AllToolsRoute
import app.openscanner.core.navigation.DocumentHistoryRoute
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import app.openscanner.core.ui.viewer.ViewerPageSize
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.feature.viewer.impl.R as ViewerR
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * One PDF on the viewer (M3 3.1, FR-VWR-001 to FR-VWR-004; M3 3.2): a library document, or a file another app shared.
 *
 * The ViewModel holds what the viewer is doing; this composes it. [PdfViewerContent] is the same screen given its state, so a
 * screenshot can show any state without a document.
 */
@Composable
fun PdfViewerScreen(
    source: ViewerSource,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    overlays: List<ViewerPageOverlay> = emptyList(),
    /** The page tools that apply to this document, for the overflow menu. Null shows none. */
    toolMenu: ViewerToolMenu? = null,
    /** Opens the screen a chosen tool goes to. */
    onOpenTool: (NavKey) -> Unit = {},
    /** True when the screen is opened as the Fill and sign tool, so Fill & Sign is on from the start (M4 4.1). */
    startFillSign: Boolean = false,
) {
    val viewModel = osAssistedViewModel<PdfViewerViewModel>(
        extras = extrasOf(source),
        key = "pdf-viewer-${source.passwordKey}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(startFillSign) {
        if (startFillSign) viewModel.onAction(PdfViewerAction.FillSign(FillSignAction.Activate(true)))
    }
    val images by viewModel.images.collectAsStateWithLifecycle()
    // The tools of phase 4.4 and the page tools of phase 3.5 work on a library document; an outside file has neither.
    // Only a library document has a DocumentId: the page layers, the page tools and the tool menu are for it, not for an outside file.
    val libraryId = (source as? ViewerSource.Library)?.documentId
    // The page tools, ranked as the document screen's Do more sheet ranks them (R.fixB2).
    val doMore by produceState<DoMoreOffer?>(initialValue = null, libraryId, toolMenu) {
        value = if (libraryId == null) null else toolMenu?.doMoreFor(libraryId)
    }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The photo picker: the system's own picker, so the app never reads the library. A cancelled pick changes nothing.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val picture = withContext(Dispatchers.IO) { decodePicture(context.contentResolver, uri) }
                viewModel.onAction(PdfViewerAction.Annotate(AnnotateAction.PictureChosen(picture)))
            }
        }
    }
    // The exchange files (FR-ANN-012): the person names the file first, then its bytes are written or read. The bytes are moved on the IO
    // dispatcher; the annotations themselves are read and written by the ViewModel.
    val exchangeName = stringResource(ViewerR.string.os_feature_viewer_impl_annotate_exchange_name)
    // A file that could not be written is said on screen, so the person does not believe the annotations were exported.
    var exportFailed by remember { mutableStateOf(false) }
    LaunchedEffect(exportFailed) {
        if (exportFailed) {
            delay(EXPORT_NOTE_MILLIS)
            exportFailed = false
        }
    }
    val writeExport: (Uri, Boolean) -> Unit = { uri, xfdf ->
        viewModel.exportAnnotations(xfdf) { bytes ->
            scope.launch {
                // A null stream means the provider gave no place to write to, which is as much a failure as an exception.
                val written = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }.getOrNull() != null
                }
                exportFailed = !written
            }
        }
    }
    val readImport: (Uri, Boolean) -> Unit = { uri, xfdf ->
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            viewModel.importAnnotations(xfdf, bytes ?: ByteArray(0))
        }
    }
    val exportXfdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XFDF_MIME)) { uri ->
        uri?.let { writeExport(it, true) }
    }
    val exportFdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FDF_MIME)) { uri ->
        uri?.let { writeExport(it, false) }
    }
    val importXfdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { readImport(it, true) }
    }
    val importFdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { readImport(it, false) }
    }
    // An outside file that cannot be shown can be handed to another app that reads PDFs (R.14d2); a library document has no address to hand.
    val chooserTitle = stringResource(ViewerR.string.os_feature_viewer_impl_failure_other_app)
    val openElsewhere: (() -> Unit)? = (source as? ViewerSource.External)?.let { external ->
        {
            openInAnotherApp(context, external.uri, chooserTitle)
            Unit
        }
    }
    // A page whose own text is unusable reads its OCR text (M3 5.2, FR-OCR-008); the viewer says so in one quiet line.
    val ocrPages by viewModel.ocrPages.collectAsStateWithLifecycle()
    Box(modifier) {
        PdfViewerContent(
            state = state,
            images = images,
            onAction = viewModel::onAction,
            onBack = onBack,
            // Only a web or mail address leaves the app. The question offers no other, and this keeps it so if one is asked.
            onOpenExternal = { uri -> if (isOpenableLink(uri)) uriHandler.openUri(uri) },
            overlay = { glass ->
                if (libraryId != null) {
                    ViewerProHost(documentId = libraryId, state = state, onAction = viewModel::onAction, glass = glass)
                }
            },
            onPickImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            modifier = Modifier.fillMaxSize(),
            documentId = libraryId,
            overlays = overlays,
            doMore = doMore,
            onOpenTool = onOpenTool,
            onExportAnnotations = { xfdf ->
                if (xfdf) exportXfdf.launch("$exchangeName.xfdf") else exportFdf.launch("$exchangeName.fdf")
            },
            onImportAnnotations = { xfdf ->
                if (xfdf) {
                    importXfdf.launch(arrayOf(XFDF_MIME, TEXT_XML_MIME, OCTET_STREAM_MIME))
                } else {
                    importFdf.launch(arrayOf(FDF_MIME, OCTET_STREAM_MIME))
                }
            },
            onOpenElsewhere = openElsewhere,
        )
        if (ocrPages.isNotEmpty()) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_ocr_note),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkFaint,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp),
            )
        }
        // Unsaved annotations went with the old copy of the file when it changed: the person is told, until they dismiss it.
        if (state.annotationsDiscarded) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 36.dp, start = 16.dp, end = 16.dp)
                    .background(OsTheme.colors.surfaceRaised, RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotations_discarded),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.ink,
                )
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_annotations_discarded_dismiss),
                    onClick = { viewModel.onAction(PdfViewerAction.DismissDiscardNotice) },
                )
            }
        }
        if (exportFailed) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_export_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.ink,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .background(OsTheme.colors.surfaceRaised, RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

/** The viewer while its document opens: the back control and a spinner, so the screen is never blank with no way out. */
@Composable
private fun ViewerLoading(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier) {
        OsIconButton(
            icon = OsIcons.Back,
            contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_back),
            onClick = onBack,
            modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
        )
        val opening = stringResource(ViewerR.string.os_feature_viewer_impl_opening)
        CircularProgressIndicator(
            modifier = Modifier.align(Alignment.Center).semantics { contentDescription = opening },
            color = OsTheme.colors.accent,
        )
    }
}

private fun extrasOf(source: ViewerSource): CreationExtras = MutableCreationExtras().apply {
    set(PdfViewerViewModel.SOURCE, source)
}

/**
 * The viewer's screen given its state: the pages, the glass chrome, the panels, the selection and the questions it may ask.
 *
 * [overlays] are layers drawn over the pages for [documentId] (M3 3.4 placed signatures). They sit above the pages and below the
 * chrome, so a screenshot without any overlays is the plain viewer.
 */
@Composable
fun PdfViewerContent(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
    onBack: () -> Unit,
    onOpenExternal: (String) -> Unit,
    /** Drawn over the viewer with the viewer's glass; the tools (M4 4.4) come in through it. Nothing by default. */
    overlay: @Composable (GlassState) -> Unit = {},
    modifier: Modifier = Modifier,
    documentId: DocumentId? = null,
    overlays: List<ViewerPageOverlay> = emptyList(),
    onPickImage: () -> Unit = {},
    /** The "Do more" offer for the library document: the page tools, ranked (R.fixB2). Null when there is no document. */
    doMore: DoMoreOffer? = null,
    onOpenTool: (NavKey) -> Unit = {},
    /** Writes the annotations to an XFDF (true) or FDF (false) file the person names (FR-ANN-012). */
    onExportAnnotations: (Boolean) -> Unit = {},
    /** Reads the annotations of an XFDF (true) or FDF (false) file the person picks (FR-ANN-012). */
    onImportAnnotations: (Boolean) -> Unit = {},
    /** Hands the file to another app that reads PDFs; null when it has no address to hand (a library document). R.14d2. */
    onOpenElsewhere: (() -> Unit)? = null,
) {
    val glass = rememberGlassState()
    val context = LocalContext.current
    // A protected PDF that is reading keeps the screen on only while the person asks for it (FR-VWR-006).
    val view = LocalView.current
    DisposableEffect(state.keepAwake) {
        view.keepScreenOn = state.keepAwake
        onDispose { view.keepScreenOn = false }
    }
    val shareTitle = stringResource(ViewerR.string.os_feature_viewer_impl_share_title)
    val mode = modeOf(state)
    // A mode is left with the header's back arrow or the system back (R.14d2): annotate returns to reading; Fill and sign is opened as
    // its own tool, so leaving it leaves the screen, and the session saves what is unsaved when the screen goes.
    val leaveMode: () -> Unit = {
        when (mode) {
            ViewerMode.ANNOTATE -> onAction(PdfViewerAction.Annotate(AnnotateAction.Activate(false)))
            ViewerMode.FILL_SIGN, null -> onBack()
        }
    }
    BackHandler(enabled = mode == ViewerMode.ANNOTATE) { leaveMode() }
    // The paper runs under the system bars; the pages and the chrome stop at them. The app gives screens no insets, and the viewer's
    // top bar sat under the status bar (its buttons could not be tapped) and its bottom bar under the navigation bar.
    Box(modifier = modifier.fillMaxSize().background(OsTheme.colors.background).systemBarsPadding()) {
        val failure = state.failure
        val prompt = state.passwordPrompt
        if (failure == ViewerFailure.PASSWORD && prompt != null) {
            PasswordSheet(
                prompt = prompt,
                glass = glass,
                onSubmit = { password, remember -> onAction(PdfViewerAction.SubmitPassword(password, remember)) },
                onBack = onBack,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (failure != null) {
            // A failure is a state to fix, not a dead end (P1, R.14d2): plain words, the fix first, and another way out.
            ViewerFailureState(
                failure = failure,
                library = documentId != null,
                canOpenElsewhere = onOpenElsewhere != null,
                onWay = { way ->
                    when (way) {
                        FailureWay.ENTER_PASSWORD -> onAction(PdfViewerAction.AskPassword)
                        FailureWay.VERSIONS -> if (documentId != null) onOpenTool(DocumentHistoryRoute(documentId.value)) else onBack()
                        FailureWay.OTHER_APP -> if (onOpenElsewhere != null) onOpenElsewhere() else onBack()
                        FailureWay.BACK -> onBack()
                    }
                },
            )
        } else if (state.loading) {
            // The document is still opening, or reloading after a save: the way out stays in reach, and the work is visible.
            ViewerLoading(onBack = onBack, modifier = Modifier.fillMaxSize())
        } else {
            PagesCanvas(
                state = state,
                images = images,
                onAction = onAction,
                glass = glass,
                modifier = Modifier.fillMaxSize(),
            )
            // The signature layers sit over the pages and under the chrome. They are suspended while annotate mode owns the pages, so
            // the two never draw or take touches at the same time (placement and annotation are exclusive).
            if (documentId != null && overlays.isNotEmpty()) {
                PageOverlays(
                    documentId = documentId,
                    state = state,
                    overlays = overlays,
                    glass = glass,
                    // A Pro tool that owns the pages suspends the signature layer too, so a signature sheet closes while one is open.
                    suspended = state.annotate.active || state.proTool != null || state.fill.active,
                )
            }
            // Annotate mode's drawing layer sits over the pages and under the chrome, so the chrome still takes its own taps.
            if (state.annotate.active) {
                AnnotateOverlay(state = state, onAction = onAction, modifier = Modifier.fillMaxSize())
            }
            // Fill & Sign's layer outlines the fields and takes the taps that focus them or place a mark (M4 4.1).
            if (state.fill.active) {
                FillSignOverlay(state = state, onAction = onAction, modifier = Modifier.fillMaxSize())
                state.loupe?.let { loupe -> FillLoupeBubble(loupe = loupe, glass = glass) }
            }
            SelectionHandles(state = state, onAction = onAction)
            if (mode != null) {
                ViewerModeHeader(
                    mode = mode,
                    documentTitle = state.title,
                    onBack = leaveMode,
                    glass = glass,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            } else {
                ChromeTop(
                    state = state,
                    onBack = onBack,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.TopCenter),
                    doMore = doMore,
                    onOpenTool = onOpenTool,
                    // All tools opens on this document, as the document screen's sheet opens it (R.6).
                    onAllTools = { documentId?.let { onOpenTool(AllToolsRoute(it.value)) } },
                )
            }
            // A change over the whole document shows how far it has got, under the header (R.14d2).
            state.annotate.work?.let { work ->
                AnnotateWorkCard(work = work, modifier = Modifier.align(Alignment.TopCenter).padding(top = WORK_CARD_TOP))
            }
            if (state.annotate.active) {
                AnnotateToolbar(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    onPickImage = onPickImage,
                )
            } else if (state.fill.active) {
                FillSignPanel(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            } else {
                ChromeBottom(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            if (state.fill.profileOpen) {
                FillProfileSheet(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (state.fill.applyOpen) {
                FillApplySheet(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (state.fill.datePickerOpen) {
                FillDatePicker(state = state, onAction = onAction)
            }
            state.annotate.pending?.let { pending ->
                AnnotatePendingPanel(
                    pending = pending,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            // The comments panel steps aside while a reply or a note is being written, so the two never sit on top of each other.
            if (state.annotate.listOpen && state.annotate.pending == null) {
                AnnotateCommentsPanel(
                    state = state,
                    onAction = onAction,
                    glass = glass,
                    onExportAnnotations = onExportAnnotations,
                    onImportAnnotations = onImportAnnotations,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            state.annotate.voice?.let { voice ->
                AnnotateVoicePanel(
                    voice = voice,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            state.annotate.message?.let { message ->
                AnnotateMessageBar(
                    message = message,
                    onAction = onAction,
                    glass = glass,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            state.selection?.let { selection ->
                SelectionBar(
                    selection = selection,
                    glass = glass,
                    onAction = onAction,
                    onCopy = { text -> copyToClipboard(context, state.title, text) },
                    onShare = { text -> shareText(context, text, shareTitle) },
                    onMore = { onAction(PdfViewerAction.ShowPanel(ViewerPanel.TEXT_ACTIONS)) },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            PanelHost(state = state, images = images, onAction = onAction, glass = glass)
        }
        ExternalLinkQuestion(
            uri = state.externalLink,
            glass = glass,
            onOpen = { uri ->
                onOpenExternal(uri)
                onAction(PdfViewerAction.ExternalLinkClosed)
            },
            onCancel = { onAction(PdfViewerAction.ExternalLinkClosed) },
        )
        // The tools (the table selection and the tool sheet) and annotate mode own the pages one at a time: while annotating, the
        // tools are not drawn, so they never take a touch that belongs to the annotation layer.
        if (!state.annotate.active) overlay(glass)
    }
}

/**
 * The pages, drawn from the tiles the ViewModel holds, with the gestures that move and zoom them, select text on a long press, and
 * show the selection.
 *
 * Each gesture is handed to the ViewModel as it happens, so the drawing is always of the latest state. A fling carries on after
 * the finger lifts, decelerating, and a new touch stops it.
 */
@Composable
private fun PagesCanvas(
    state: PdfViewerState,
    images: Map<TileKey, Bitmap>,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val latest by rememberUpdatedState(state)
    val scope = rememberCoroutineScope()
    val paper = OsTheme.colors.surfaceRaised
    val accent = OsTheme.colors.accent
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_pages_description)
    Canvas(
        modifier = modifier
            .glassSource(glass)
            .onSizeChanged { onAction(PdfViewerAction.Viewport(it.width.toFloat(), it.height.toFloat())) }
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                // While annotating, taps belong to the annotation layer, not to the chrome.
                detectTapGestures(
                    onTap = { if (!latest.annotate.active && !latest.fill.active) onAction(PdfViewerAction.Tap(it.x, it.y)) },
                    onDoubleTap = { if (!latest.annotate.active && !latest.fill.active) onAction(PdfViewerAction.DoubleTap(it.x, it.y)) },
                    // Text selection is off while annotate mode is on: the pen draws, and a long press is not a selection.
                    onLongPress = { if (!latest.annotate.active && !latest.fill.active) onAction(PdfViewerAction.SelectAt(it.x, it.y)) },
                )
            }
            .pointerInput(Unit) {
                val fling = FlingState()
                detectViewerGestures(
                    pans = { type -> !latest.annotate.active || (type == PointerType.Touch && !latest.annotate.fingerDraws) },
                    onGestureStart = { fling.stop() },
                    onMove = { centroid, pan, zoom ->
                        if (zoom != 1f) onAction(PdfViewerAction.ZoomBy(zoom, centroid.x, centroid.y))
                        // The finger moves the content with it, so the scroll moves the other way.
                        onAction(PdfViewerAction.Moved(dx = -pan.x, dy = -pan.y))
                    },
                    onRelease = { velocity ->
                        fling.start(scope, velocity) { delta ->
                            onAction(PdfViewerAction.Moved(dx = -delta.x, dy = -delta.y))
                        }
                    },
                )
            },
    ) {
        val layout = state.layout ?: return@Canvas
        val scroll = state.scroll
        val viewportWidth = size.width
        val viewportHeight = size.height
        // The size each page is laid out at: its content box while trim margins are on, as the layout itself uses.
        val sizeOf = { page: Int ->
            state.layoutSize(page) ?: state.layoutSize(0) ?: PdfSize(FALLBACK_WIDTH, FALLBACK_HEIGHT)
        }
        val held = images.keys
        val hits = if (state.search.open) state.search.hits else emptyList()
        val activeHit = state.search.active
        val scale = layout.pixelsPerPoint
        for (frame in layout.framesIn(scroll.x, scroll.y, scroll.x + viewportWidth, scroll.y + viewportHeight)) {
            drawRect(
                color = paper,
                topLeft = Offset(frame.left - scroll.x, frame.top - scroll.y),
                size = Size(frame.width, frame.height),
            )
            for (piece in ViewerPlan.pieces(layout, sizeOf, frame, scroll, viewportWidth, viewportHeight, held)) {
                val bitmap = images[piece.source] ?: continue
                drawImage(
                    image = bitmap.asImageBitmap(),
                    srcOffset = IntOffset(piece.src.left.roundToInt(), piece.src.top.roundToInt()),
                    srcSize = IntSize(
                        (piece.src.right - piece.src.left).roundToInt().coerceAtLeast(1),
                        (piece.src.bottom - piece.src.top).roundToInt().coerceAtLeast(1),
                    ),
                    dstOffset = IntOffset(
                        (piece.dst.left - scroll.x).roundToInt(),
                        (piece.dst.top - scroll.y).roundToInt(),
                    ),
                    dstSize = IntSize(
                        (piece.dst.right - piece.dst.left).roundToInt().coerceAtLeast(1),
                        (piece.dst.bottom - piece.dst.top).roundToInt().coerceAtLeast(1),
                    ),
                )
            }
            for ((index, hit) in hits.withIndex()) {
                if (hit.page != frame.page) continue
                val color = if (index == activeHit) accent.copy(alpha = ACTIVE_HIT_ALPHA) else accent.copy(alpha = HIT_ALPHA)
                // A trimmed page starts at its crop's corner, so a hit is drawn from there.
                val crop = state.cropOf(frame.page)
                val cropLeft = crop?.left ?: 0f
                val cropTop = crop?.top ?: 0f
                for (rect in hit.rects) {
                    drawRect(
                        color = color,
                        topLeft = Offset(
                            frame.left + (rect.left - cropLeft) * scale - scroll.x,
                            frame.top + (rect.top - cropTop) * scale - scroll.y,
                        ),
                        size = Size(rect.width * scale, rect.height * scale),
                    )
                }
            }
        }
        // The selection is drawn over the pages, one band per line.
        state.selection?.let { selection ->
            val frame = layout.frameOf(selection.page)
            if (frame != null) {
                val crop = state.cropOf(selection.page)
                val cropLeft = crop?.left ?: 0f
                val cropTop = crop?.top ?: 0f
                for (rect in selection.rects) {
                    drawRect(
                        color = accent.copy(alpha = SELECTION_ALPHA),
                        topLeft = Offset(
                            frame.left + (rect.left - cropLeft) * scale - scroll.x,
                            frame.top + (rect.top - cropTop) * scale - scroll.y,
                        ),
                        size = Size(rect.width * scale, rect.height * scale),
                    )
                }
            }
        }
    }
}

/**
 * The two handles of a selection, at the start of its first line and the end of its last one. A handle is dragged by its own
 * touch target, and each move reports where the finger is, so the selection snaps to whole words under it.
 */
@Composable
private fun SelectionHandles(state: PdfViewerState, onAction: (PdfViewerAction) -> Unit) {
    val selection = state.selection ?: return
    val layout = state.layout ?: return
    val frame = layout.frameOf(selection.page) ?: return
    val first = selection.rects.firstOrNull() ?: return
    val last = selection.rects.lastOrNull() ?: return
    val scale = layout.pixelsPerPoint
    val scroll = state.scroll
    // A trimmed page's text is in its own points; the handles sit where the crop's corner puts them.
    val crop = state.cropOf(selection.page)
    val cropLeft = crop?.left ?: 0f
    val cropTop = crop?.top ?: 0f
    HandleGrip(
        at = Offset(
            frame.left + (first.left - cropLeft) * scale - scroll.x,
            frame.top + (first.bottom - cropTop) * scale - scroll.y,
        ),
        handle = SelectionHandle.START,
        onAction = onAction,
    )
    HandleGrip(
        at = Offset(
            frame.left + (last.right - cropLeft) * scale - scroll.x,
            frame.top + (last.bottom - cropTop) * scale - scroll.y,
        ),
        handle = SelectionHandle.END,
        onAction = onAction,
    )
}

/** One handle: a knob at [at] on the page, with a touch target around it that drags the end of the selection. */
@Composable
private fun HandleGrip(
    at: Offset,
    handle: SelectionHandle,
    onAction: (PdfViewerAction) -> Unit,
) {
    val latest by rememberUpdatedState(at)
    val description = stringResource(
        if (handle == SelectionHandle.START) {
            ViewerR.string.os_feature_viewer_impl_selection_handle_start
        } else {
            ViewerR.string.os_feature_viewer_impl_selection_handle_end
        },
    )
    val accent = OsTheme.colors.accent
    Box(
        modifier = Modifier
            // The touch target is centred on the point the handle marks, so the knob sits on the text's bottom edge.
            .offset {
                val half = HANDLE_TOUCH.toPx() / 2f
                IntOffset((latest.x - half).roundToInt(), (latest.y - half).roundToInt())
            }
            .size(HANDLE_TOUCH)
            .semantics { contentDescription = description }
            .pointerInput(handle) {
                var origin = Offset.Zero
                var moved = Offset.Zero
                detectDragGestures(
                    onDragStart = { local ->
                        // The finger's place at the start, in screen pixels: the handle's centre plus where the touch landed in it.
                        origin = Offset(
                            latest.x - size.width / 2f + local.x,
                            latest.y - size.height / 2f + local.y,
                        )
                        moved = Offset.Zero
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        moved += amount
                        onAction(PdfViewerAction.DragSelection(handle, origin.x + moved.x, origin.y + moved.y))
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(HANDLE_KNOB)
                .background(accent, CircleShape),
        )
    }
}

/**
 * The contributed page layers, given what the viewer shows right now: the zoom, the scroll and where each page is laid out. A
 * layer is recomposed only when that changes, so a drawn signature follows the page as it scrolls and zooms.
 */
@Composable
private fun PageOverlays(
    documentId: DocumentId,
    state: PdfViewerState,
    overlays: List<ViewerPageOverlay>,
    glass: GlassState,
    suspended: Boolean,
) {
    val layout = state.layout ?: return
    val scroll = state.scroll
    val sizes = state.sizes
    val context = remember(documentId, layout, scroll, sizes, state.pageCount, state.currentPage, glass, suspended) {
        ViewerOverlayContext(
            documentId = documentId,
            pageCount = state.pageCount,
            currentPage = state.currentPage,
            pixelsPerPoint = layout.pixelsPerPoint,
            glass = glass,
            suspended = suspended,
            origins = { page ->
                layout.frames.getOrNull(page)?.let { Offset(it.left - scroll.x, it.top - scroll.y) }
            },
            sizes = { page -> sizes[page]?.let { ViewerPageSize(it.width, it.height) } },
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        overlays.forEach { overlay -> overlay.Overlay(context = context, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * Reads one gesture from the first touch to the last finger up: pinches zoom about their centre, drags pan, and the velocity at
 * release is handed on for the fling. Movement is consumed so nothing else takes it.
 */
private suspend fun PointerInputScope.detectViewerGestures(
    pans: (PointerType) -> Boolean,
    onGestureStart: () -> Unit,
    onMove: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onRelease: (velocity: Offset) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // A pointer the viewer does not pan with (a stylus while annotating) is left to the annotation layer.
        if (!pans(down.type)) return@awaitEachGesture
        onGestureStart()
        val tracker = VelocityTracker()
        var pressed: Boolean
        do {
            val event = awaitPointerEvent()
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (zoom != 1f || pan != Offset.Zero) {
                onMove(event.calculateCentroid(useCurrent = true), pan, zoom)
            }
            event.changes.forEach { change ->
                tracker.addPosition(change.uptimeMillis, change.position)
                if (change.positionChanged()) change.consume()
            }
            pressed = event.changes.any { it.pressed }
        } while (pressed)
        val velocity = tracker.calculateVelocity()
        onRelease(Offset(velocity.x, velocity.y))
    }
}

/** Keeps a fling running after the finger lifts; the next touch stops it. */
internal class FlingState {
    private var job: Job? = null

    /** Each axis decays on its own; [onDelta] is told how far each one moved, one axis at a time, in the order they report. */
    fun start(scope: CoroutineScope, velocity: Offset, onDelta: (Offset) -> Unit) {
        job?.cancel()
        if (velocity.getDistance() < MIN_FLING_PX_PER_SECOND) return
        job = scope.launch {
            coroutineScope {
                launch { decay(velocity.x) { onDelta(Offset(it, 0f)) } }
                launch { decay(velocity.y) { onDelta(Offset(0f, it)) } }
            }
        }
    }

    /** Reports how far one axis moves while its velocity decays, as the change since the last report. */
    private suspend fun decay(initialVelocity: Float, onDelta: (Float) -> Unit) {
        if (initialVelocity == 0f) return
        val animation = Animatable(0f)
        var last = 0f
        animation.animateDecay(initialVelocity, exponentialDecay()) {
            val delta = value - last
            last = value
            onDelta(delta)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

private val WORK_CARD_TOP = 88.dp
private val HANDLE_TOUCH = 48.dp
private val HANDLE_KNOB = 14.dp
private const val FALLBACK_WIDTH = 612f
private const val FALLBACK_HEIGHT = 792f
private const val HIT_ALPHA = 0.28f
private const val ACTIVE_HIT_ALPHA = 0.6f
private const val SELECTION_ALPHA = 0.32f
private const val MIN_FLING_PX_PER_SECOND = 120f
private const val EXPORT_NOTE_MILLIS = 4_000L
private const val XFDF_MIME = "application/xml"
private const val FDF_MIME = "application/vnd.fdf"
private const val TEXT_XML_MIME = "text/xml"
private const val OCTET_STREAM_MIME = "application/octet-stream"
