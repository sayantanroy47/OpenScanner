// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.camera.CameraModeSettings
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.designsystem.component.CameraChrome
import app.openscanner.core.designsystem.component.LevelBubble
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.cameraChrome
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.CaptureFlash
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OpenScannerThemeForced
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.imaging.Guidance
import app.openscanner.core.domain.imaging.SheetComposer
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.osScreenViewModel
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.EvidenceCapture
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.camera.impl.barcode.BarcodeResultSheet
import app.openscanner.feature.camera.impl.facade.CameraFacade
import app.openscanner.feature.camera.impl.facade.LensOption
import app.openscanner.feature.onboarding.api.FirstRunEvent
import app.openscanner.feature.onboarding.api.FirstRunFlow
import app.openscanner.feature.onboarding.api.FirstRunStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The viewfinder (FR-CAP-007, FR-CAP-009, FR-CAP-010).
 *
 * Manual shutter, single and batch capture, a page tray with reorder, retake and delete, a page
 * counter, torch, grid, level and the shutter-sound toggle. The camera always uses the theme's dark
 * variant, and its controls use the frosted glass tier over the live image (PRD 12, ADR-0011).
 *
 * The detection overlay and auto-capture arrive in Phases 5 and 6; the viewfinder is deliberately
 * complete without them, so a page can be captured on any device today.
 */
@Composable
fun CameraScreen(
    requestedModeId: String?,
    persistence: CapturePersistence,
    repository: DocumentRepository,
    actions: DocumentActions,
    modes: CaptureModeRegistry,
    facadeFactory: (android.content.Context) -> CameraFacade,
    onFinished: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Opens the ID photo maker on a page, when the mode asks for it (M1 1.20-02); null goes to [onFinished] instead.
     */
    onIdPhoto: ((documentId: String, pageId: String) -> Unit)? = null,
    /** Puts an ID card's two sides on one sheet; null when this build has no composer (M1 1.7-03). */
    sheets: SheetComposer? = null,
    /** Reads codes for the barcode mode; null when this build has no reader (M1 1.7-08). */
    barcodes: BarcodeDecoder? = null,
    /** The log of what the barcode mode read (M1 1.7-09). */
    barcodeHistory: BarcodeHistory? = null,
    /** Reads a still for Text grab; null when this build has no recogniser (M1 1.15-01). */
    textGrabber: TextGrabber? = null,
    /** Combines shots of a print into one page without glare (M1 1.20-01). */
    pageMoves: PageMoves? = null,
    /** What Evidence mode asks of the app: where the phone is, and the stamp (M1 1.23-02). */
    evidence: EvidenceCapture? = null,
    /** The shortest gap between two viewfinder frames the detector looks at, from the device tier (M1 1.24-01). */
    analysisIntervalMillis: Long = 0,
    /** Opens that log. */
    onOpenBarcodeHistory: () -> Unit = {},
    /** The page detector, or null when this build has none (FR-CAP-002). */
    detectors: DetectorRegistry? = null,
    /** The scanning settings, so auto-capture follows what the user chose (Settings, Scanning). */
    scanning: TypedSettingsStore<ScanningSettings>? = null,
    /** A document to reopen, or null to start a new one (FR-CAP-010). */
    resumeDocumentId: DocumentId? = null,
    /** A page the next capture replaces (FR-CAP-009). */
    retakePageId: PageId? = null,
    oneDocument: Boolean = false,
    /** The one Trash (Milestone R D3): where a deleted page and a discarded scan wait, and where their Undo takes them from. */
    trash: TrashRepository? = null,
    /** The carousel's modes and their use counts (R.10); null keeps the defaults. */
    cameraModes: TypedSettingsStore<CameraModeSettings>? = null,
    /** The first run (R.12): the first scan opens in Document mode, with the modes and the settings out of sight. */
    firstRun: Boolean = false,
    /**
     * Runs once when the first run opens, so the first-run flag is written and the screens are not shown again, and the
     * privacy promise is due: the first save after this shows it, whether or not the session is finished (R.12).
     */
    onFirstRunStarted: suspend () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Read once: the title names the session's draft when it is made, and a formatter built on every recomposition (the
    // screen recomposes with each analysed frame) was garbage for nothing.
    val stamp = remember { sessionStamp() }
    val sessionTitle = stringResource(R.string.os_feature_camera_impl_session_title, stamp)

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    // The first run's step (R.12): the intro until "Turn on the camera", the system prompt, then the live camera or the Library.
    var firstRunStep by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.Opened(cameraGranted = hasPermission)))
    }
    val dismissFirstRun by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        firstRunStep = FirstRunFlow.next(firstRunStep, FirstRunEvent.Answered(granted = granted))
    }

    LaunchedEffect(Unit) {
        // After a refusal the system would show its prompt again on every entry; the explainer's button asks instead,
        // once the person has read why.
        val refusedBefore = (context as? android.app.Activity)
            ?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
        if (firstRun) {
            onFirstRunStarted()
        } else if (!hasPermission && !refusedBefore) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    LaunchedEffect(firstRunStep) {
        if (FirstRunFlow.leavesFirstRun(firstRunStep)) dismissFirstRun()
    }
    // After a permanent denial the only way in is the system settings page; re-read the grant whenever
    // the screen comes back to the foreground, or the explainer would stay up after the user allowed it.
    LifecycleResumeEffect(Unit) {
        hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }

    // The camera is always dark, so its bar icons are light whatever the app's theme; the app's own choice comes back
    // when the camera closes.
    val view = androidx.compose.ui.platform.LocalView.current
    val appDark = OsTheme.spec.dark
    androidx.compose.runtime.DisposableEffect(view, appDark) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = !appDark
            bars?.isAppearanceLightNavigationBars = !appDark
        }
    }
    if (!hasPermission) {
        CameraTheme {
            if (firstRun) {
                // The first run asks only when the person says so; a refusal leads to the Library (R.12).
                FirstRunIntro(
                    onTurnOn = {
                        firstRunStep = FirstRunFlow.next(firstRunStep, FirstRunEvent.TurnOn)
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onLookAround = {
                        firstRunStep = FirstRunFlow.next(firstRunStep, FirstRunEvent.LookAround)
                    },
                    modifier = modifier,
                )
            } else {
                CameraPermissionExplainer(
                    onRequest = {
                        // Once the system stops asking (a second refusal, or "don't ask again"), a request does nothing at
                        // all, so the button goes to the app's settings, where the grant can be given.
                        val permanentlyDenied = (context as? android.app.Activity)
                            ?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
                        if (permanentlyDenied) {
                            openAppSettings(context)
                        } else {
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    onOpenSettings = { openAppSettings(context) },
                    onDismiss = onDismiss,
                    modifier = modifier,
                )
            }
        }
        return
    }

    val splitTitleTemplate = stringResource(R.string.os_feature_camera_impl_split_title)
    val pageTitleTemplate = stringResource(R.string.os_feature_camera_impl_trash_page_title)
    val viewModel = osScreenViewModel(key = "camera") {
        CameraViewModel(
            detectors = detectors,
            persistence = persistence,
            repository = repository,
            actions = actions,
            modes = modes,
            sheets = sheets,
            barcodes = barcodes,
            barcodeHistory = barcodeHistory,
            textGrabber = textGrabber,
            pageMoves = pageMoves,
            evidence = evidence,
            analysisIntervalMillis = analysisIntervalMillis,
            // Built with the view model and kept for its life: a facade made per composition was a second camera object
            // after the screen came back from one pushed over it, with the viewfinder bound through one and the shutter
            // taking pictures through the other.
            facade = facadeFactory(context),
            requestedModeId = requestedModeId,
            resumeDocumentId = resumeDocumentId,
            retakePageId = retakePageId,
            oneDocument = oneDocument,
            scanning = scanning,
            sessionTitle = sessionTitle,
            splitTitleTemplate = splitTitleTemplate,
            trash = trash,
            pageTitleTemplate = pageTitleTemplate,
            cameraModes = cameraModes,
            firstRun = firstRun,
            // The two-sided pass, the book's start page and Several are kept beside a draft, so a process killed mid-scan gives them back.
            draftViews = DraftViewStore(java.io.File(context.filesDir, DRAFT_VIEWS_DIR)),
        )
    }
    // Back in front after a background stop, CameraX has rebound the camera without a start: the torch and a focus lock are re-applied.
    LifecycleResumeEffect(viewModel) {
        viewModel.onLifecycleResumed()
        onPauseOrDispose { }
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The per-frame values (A1b-019): held as a State and read only inside the composables that draw them, so an analysed
    // frame recomposes the outline, the guidance and the countdown, not this whole screen.
    val live = viewModel.liveState.collectAsStateWithLifecycle()
    val readyToCapture = remember(live) { derivedStateOf { live.value.guidance.readyToCapture } }

    // Evidence mode records where the phone is, so it asks - once, with the reason - the first time the mode is on the
    // screen
    // (M1 1.23-02, FR-SEC-007). Declining is fine: the record then says that no location was available.
    var located by remember { mutableStateOf(evidence?.canLocate() == true) }
    var askedLocation by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        located = result.values.any { it }
        askedLocation = true
    }

    // Finishing is the view model job (the mode post-processing and promoting the draft); the screen only
    // leaves once it says the document is ready.
    val currentOnFinished by androidx.compose.runtime.rememberUpdatedState(onFinished)
    val currentOnIdPhoto by androidx.compose.runtime.rememberUpdatedState(onIdPhoto)
    val undoHost = app.openscanner.core.ui.LocalUndoHost.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val resources = androidx.compose.ui.platform.LocalResources.current
    LaunchedEffect(state.finishedDocumentId) {
        val finished = state.finishedDocumentId ?: return@LaunchedEffect
        // What finishing took out is said on the way out, with a way back (M1 1.16-02): the message outlives this
        // screen.
        state.finishNotice?.let { notice ->
            if (notice.droppedBlanks.isNotEmpty()) {
                val count = notice.droppedBlanks.size
                val dropped = R.plurals.os_feature_camera_impl_blank_backs_dropped
                undoHost?.showUndo(
                    message = resources.getQuantityString(dropped, count, count),
                    undoLabel = undoLabel,
                ) {
                    // With Trash the blanks come back from it, which also empties their Trash rows.
                    // Without it they are re-inserted.
                    if (notice.droppedBlankItems.isEmpty()) {
                        actions.restorePages(notice.droppedBlanks)
                    } else {
                        notice.droppedBlankItems.forEach { trash?.putBack(it) }
                    }
                }
            }
            notice.stitched?.let { joined ->
                val said = if (joined) {
                    R.string.os_feature_camera_impl_long_joined
                } else {
                    R.string.os_feature_camera_impl_long_kept
                }
                undoHost?.show(resources.getString(said))
            }
            notice.glareReduction?.let { reduction ->
                // How the combination went, so the person knows whether to take the shots again (M1 1.20-01).
                val message = when {
                    reduction < 0f -> {
                        resources.getString(R.string.os_feature_camera_impl_glare_not_combined)
                    }

                    reduction < GLARE_LEFT_BELOW -> {
                        resources.getString(R.string.os_feature_camera_impl_glare_left)
                    }

                    else -> {
                        val percent = (reduction * PERCENT).toInt()
                        resources.getString(R.string.os_feature_camera_impl_glare_gone, percent)
                    }
                }
                undoHost?.show(message)
            }
            if (notice.documents > 1) {
                val made = if (notice.onePerPage) {
                    R.plurals.os_feature_camera_impl_several_done
                } else {
                    R.plurals.os_feature_camera_impl_split_done
                }
                undoHost?.show(resources.getQuantityString(made, notice.documents, notice.documents))
            }
        }
        val idPhotoPage = state.finishedIdPhotoPageId
        val openIdPhoto = currentOnIdPhoto
        if (idPhotoPage != null && openIdPhoto != null) {
            openIdPhoto(finished.value, idPhotoPage.value)
        } else {
            currentOnFinished(finished.value)
        }
    }

    // A page deleted from the tray is in Trash; Undo takes it from there and the tray shows it again where it was. The
    // undo runs in the snackbar's scope, so it still puts the page back after the camera has closed.
    val pageInTrash = stringResource(R.string.os_feature_camera_impl_page_in_trash)
    LaunchedEffect(state.trashedPage?.token) {
        val trashed = state.trashedPage ?: return@LaunchedEffect
        val bin = trash ?: return@LaunchedEffect
        undoHost?.showUndo(pageInTrash, undoLabel) {
            if (bin.putBack(trashed.itemId)) viewModel.onAction(CameraAction.PageBack(trashed.itemId))
        }
    }
    // Discard closes the camera at once; the scan is in Trash and the screen behind offers Undo (the ROADMAP's call).
    val currentOnDismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    // A document that could not be reopened to add pages to closes the camera with a message (A1b-014): no draft was made.
    val resumeFailedMessage = stringResource(R.string.os_feature_camera_impl_resume_failed)
    LaunchedEffect(state.resumeFailed) {
        if (!state.resumeFailed) return@LaunchedEffect
        undoHost?.show(resumeFailedMessage)
        currentOnDismiss()
    }
    LaunchedEffect(state.discarded) {
        val discarded = state.discarded ?: return@LaunchedEffect
        val message = resources.getQuantityString(R.plurals.os_feature_camera_impl_discarded, discarded.pages, discarded.pages)
        undoHost?.showUndo(message, undoLabel) {
            discarded.documentId?.let { actions.restore(it) }
            discarded.itemIds.forEach { trash?.putBack(it) }
        }
        currentOnDismiss()
    }
    // Closing with pages this session took asks first (C1): save them, or send them to Trash. Back asks the same.
    var askClose by remember { mutableStateOf(false) }
    val unsaved = state.addedCount > 0 && state.discarded == null && state.finishedDocumentId == null
    // While the session is being finished or sent to Trash, closing waits for it: leaving then cancelled the save half-way,
    // and the question's Save would do nothing, because a second finish is refused while the first runs.
    val requestClose: () -> Unit = {
        when {
            // A shot on its crop is answered (Keep or Retake) before the camera closes; leaving under it would keep it unseen.
            state.busy || state.cropCheck != null -> {
                Unit
            }

            unsaved -> {
                askClose = true
            }

            else -> {
                onDismiss()
            }
        }
    }
    // Back is held while a shot waits on its crop check, as it is while the session is busy: the check's own Keep and Retake answer it.
    androidx.activity.compose.BackHandler(enabled = unsaved || state.busy || state.cropCheck != null) {
        if (!state.busy && state.cropCheck == null) askClose = true
    }
    if (askClose) {
        CloseWithPagesSheet(
            pages = state.addedCount,
            onSave = {
                askClose = false
                viewModel.onAction(CameraAction.Finish)
            },
            onDiscard = {
                askClose = false
                viewModel.onAction(CameraAction.Discard)
            },
            onKeepScanning = { askClose = false },
        )
    }

    var settingsOpen by remember { mutableStateOf(false) }
    var moreModesOpen by remember { mutableStateOf(false) }

    // The volume keys are a shutter while the camera is shown (M1 1.13-04), as they are in the platform camera; the
    // system gets them back the moment the camera leaves the screen, and while a sheet or a question is over the
    // viewfinder, where a press would take a picture the person is not looking at.
    val sheetOver = askClose || settingsOpen || moreModesOpen || state.editingBookStart ||
        state.textGrab != TextGrabState.None || state.barcodeResult != null || state.cropCheck != null
    val currentSheetOver by androidx.compose.runtime.rememberUpdatedState(sheetOver)
    // Auto-capture reads this too: a page is not taken behind a sheet the person is reading (see CameraUiState.sheetOver).
    LaunchedEffect(sheetOver) { viewModel.setSheetOver(sheetOver) }
    app.openscanner.core.ui.OnHardwareKey { keyCode ->
        val volume =
            keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        val shutter = volume && !currentSheetOver
        if (shutter) viewModel.onAction(CameraAction.Shutter)
        shutter
    }
    // Where the tray's stack sits on the screen, for the page lift to land on.
    var trayBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }

    CameraTheme {
        val glass = rememberGlassState()
        Box(
            modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black),
        ) {
            ViewFinder(
                facade = viewModel.cameraFacade,
                lifecycleOwner = lifecycleOwner,
                onState = viewModel::onCameraState,
                framePool = viewModel.framePool,
                onFrame = viewModel::onAnalysisFrame,
                onCapture = { viewModel.onAction(CameraAction.Shutter) },
                onLenses = viewModel::onLenses,
                onFocus = { x, y, lock -> viewModel.onAction(CameraAction.FocusAt(x, y, lock)) },
                // The lens the person chose, not the one the start reported: the report changed the key on every open
                // and bound the camera twice.
                lensKey = state.requestedLensId,
                // Codes and live text need the detail: a barcode's bars and a line's letters are lost at the usual
                // size.
                highDetail = state.readsBarcodes || state.readsTextLive,
                modifier = Modifier.fillMaxSize().glassSource(glass),
            )

            FocusRing(point = state.focusPoint)

            val haptics = rememberOsHaptics()
            LaunchedEffect(state.capturing) {
                if (state.capturing) haptics.perform(HapticCue.CAPTURE)
            }
            ShutterSound(capturing = state.capturing, userWants = state.session?.shutterSoundEnabled ?: true)

            if (state.session?.levelVisible == true) {
                // The sensor listens only while the screen is started: the camera state stays Previewing in the background.
                val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
                val started = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                LevelIndicator(
                    // The tilt is read inside the indicator, so a sensor reading redraws the needle and not the screen.
                    enabled = started && state.camera is CameraState.Previewing,
                    // Under the torch, in a chrome circle of its own: a bare needle in the middle of the picture read
                    // as a scratch on the preview.
                    // Drawn over the guidance words: its hint drops under the circle into the band where "Find a page" stands,
                    // and was cut by it (device pass D5-035).
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .zIndex(1f)
                        .statusBarsPadding()
                        .padding(top = 64.dp, end = 16.dp),
                )
            }

            LiveQuadOverlay(live = live)

            if (state.joinsPieces) {
                OverlapGhost(path = state.session?.pages?.lastOrNull()?.let { state.thumbnails[it.id] })
            }

            if (state.readsTextLive && state.textGrab == TextGrabState.None) {
                LiveTextOverlay(
                    lines = state.liveText,
                    onPick = { viewModel.onAction(CameraAction.PickLiveLine(it)) },
                )
            }

            // A mode that reads codes is not looking for a page, so the page detector's advice ("Hold still") does not
            // apply; it says what it does need. The hint is derived from the frame's guidance, so only a change of advice
            // recomposes what shows it.
            val readsBarcodes = state.readsBarcodes
            val hint by remember(live, readsBarcodes) {
                derivedStateOf { if (readsBarcodes) Guidance.Hint.NONE else live.value.guidance.hint }
            }
            val previewing = state.camera is CameraState.Previewing
            GuidanceChip(
                hint = hint,
                promptKey = if (readsBarcodes) "barcode_point" else state.promptKey,
                visible = previewing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp),
            )

            // Calm guidance (idea board 20): the page detector's advice as one or two big words in the wide cut, and
            // "Got it" in saffron the moment a page is taken.
            GuidanceWords(
                hint = hint,
                promptKey = if (readsBarcodes) "barcode_point" else state.promptKey,
                capturedCount = state.pageCount,
                capturing = state.capturing,
                visible = previewing && !state.readsTextLive,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 132.dp),
            )

            // Under the words: a light to turn on when the picture is too dark (A1-018), and a code Document mode noticed
            // (G-003). Neither stops a capture.
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 188.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                val torchAvailable = (state.camera as? CameraState.Previewing)?.torchAvailable == true
                if (hint == Guidance.Hint.TOO_DARK && torchAvailable && state.session?.torchOn == false) {
                    OsChip(
                        text = stringResource(R.string.os_feature_camera_impl_turn_on_light),
                        onClick = { viewModel.onAction(CameraAction.ToggleTorch) },
                        leading = OsIcons.Flash,
                    )
                }
                state.noticedCode?.takeIf { previewing && state.cropCheck == null }?.let { code ->
                    NoticedCodeChip(
                        code = code,
                        onOpen = { viewModel.onAction(CameraAction.OpenNoticedCode) },
                        onHide = { viewModel.onAction(CameraAction.HideNoticedCode) },
                    )
                }
            }

            CaptureFlash(visible = state.capturing)

            AccessibilityStatus(state = state, live = live)

            if (state.session?.gridVisible == true) {
                GridOverlay(Modifier.fillMaxSize())
            }

            CameraTopBar(
                state = state,
                onAction = viewModel::onAction,
                onClose = requestClose,
                onOpenSettings = { settingsOpen = true },
                settingsOpen = settingsOpen,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )

            state.lastErrorKey?.let { key ->
                CaptureErrorBanner(
                    message = stringResource(
                        when (key) {
                            "error_persist_page" -> {
                                R.string.os_feature_camera_impl_capture_failed
                            }

                            // The camera refused or never answered the shutter: the shot did not take, which is not a start failure.
                            "capture_failed", "camera_not_started" -> {
                                R.string.os_feature_camera_impl_shot_failed
                            }

                            // A device with no back camera is not a device to close other apps on.
                            "camera_unavailable" -> {
                                R.string.os_feature_camera_impl_unavailable
                            }

                            // An unexpected failure while finishing or discarding (A1b-016): the pages are still there.
                            "save_failed" -> {
                                R.string.os_feature_camera_impl_save_failed
                            }

                            "action_failed" -> {
                                R.string.os_feature_camera_impl_action_failed
                            }

                            // A draft reopened after the app closed mid-pass: its pages are kept as ordinary pages (R01a-013).
                            TWO_SIDES_NOT_KEPT -> {
                                R.string.os_feature_camera_impl_two_sides_not_kept
                            }

                            else -> {
                                R.string.os_feature_camera_impl_failed
                            }
                        },
                    ),
                    onDismiss = { viewModel.onAction(CameraAction.DismissError) },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                )
            }

            if (evidence != null && state.activeModeId == EVIDENCE_MODE && !located && !askedLocation) {
                EvidenceLocationCard(
                    onAllow = {
                        locationLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onSkip = { askedLocation = true },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                )
            }

            // Landscape puts the controls on the trailing edge, where a wide window has the room; portrait keeps the
            // bar at the bottom. A tabletop fold keeps the bar in its bottom half, below the hinge, so the viewfinder
            // is the top half (FR-UX-008).
            val windowSize = LocalOsWindowSize.current
            val density = LocalDensity.current
            val sideControls = windowSize.isLandscape && !windowSize.hasTabletopHinge
            val hingeTop = windowSize.tabletopHingeBottomPx?.let { with(density) { it.toDp() } }
            CameraBottomSheet(
                state = state,
                readyToCapture = { readyToCapture.value },
                glass = glass,
                thumbnails = state.thumbnails,
                onAction = viewModel::onAction,
                onOpenBarcodeHistory = onOpenBarcodeHistory,
                onOpenMoreModes = { moreModesOpen = true },
                onTrayBounds = { trayBounds = it },
                side = sideControls,
                modifier = if (sideControls) {
                    Modifier
                        .align(Alignment.CenterEnd)
                        .navigationBarsPadding()
                        .padding(end = 16.dp)
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .then(if (hingeTop != null) Modifier.padding(top = hingeTop) else Modifier)
                },
            )

            if (settingsOpen && !firstRun) {
                CameraSettingsSheet(
                    state = state,
                    onAction = viewModel::onAction,
                    onDismiss = { settingsOpen = false },
                )
            }
            if (moreModesOpen && !firstRun) {
                MoreModesSheet(
                    state = state,
                    onPick = {
                        viewModel.onAction(CameraAction.SelectMode(it))
                        moreModesOpen = false
                    },
                    onPin = {
                        viewModel.onAction(CameraAction.PinMode(it))
                        moreModesOpen = false
                    },
                    onDismiss = { moreModesOpen = false },
                )
            }

            // The page lift (idea board 19): the new page rises flat off the viewfinder, then drops onto the tray.
            PageLift(
                pageCount = state.pageCount,
                thumbnail = state.session?.pages?.lastOrNull()?.let { trayPicture(it, state.thumbnails) },
                trayBounds = trayBounds,
                capturing = state.capturing,
            )

            // Closing the message only closes it (A1-017): the mode behind it stays what the person chose. It comes back the
            // next time the barcode mode is chosen and still cannot read.
            var barcodeBannerClosed by remember { mutableStateOf(false) }
            LaunchedEffect(readsBarcodes) { if (!readsBarcodes) barcodeBannerClosed = false }
            if (state.barcodeUnavailable && readsBarcodes && !barcodeBannerClosed) {
                CaptureErrorBanner(
                    message = stringResource(R.string.os_feature_camera_impl_barcode_unavailable),
                    onDismiss = { barcodeBannerClosed = true },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                )
            }

            if (state.editingBookStart) {
                val (first, _) = BookCounter.nextSpread(state.bookStartPage, state.addedCount)
                BookStartSheet(
                    startPage = first,
                    onSet = { viewModel.onAction(CameraAction.SetBookStart(it)) },
                    onCancel = { viewModel.onAction(CameraAction.EditBookStart(false)) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .imePadding(),
                )
            }

            if (state.textGrab != TextGrabState.None) {
                TextGrabSheet(
                    state = state.textGrab,
                    glass = glass,
                    onDismiss = { viewModel.onAction(CameraAction.DismissTextGrab) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                )
            }

            state.barcodeResult?.let { result ->
                BarcodeResultSheet(
                    value = result,
                    glass = glass,
                    onDismiss = { viewModel.onAction(CameraAction.DismissBarcode) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                )
            }

            // Over everything, the shot just taken on its crop: the camera waits for Keep or Retake.
            state.cropCheck?.let { check ->
                CropCheckOverlay(
                    check = check,
                    onKeep = { viewModel.onAction(CameraAction.KeepCrop(it)) },
                    onRetake = { viewModel.onAction(CameraAction.RetakeShot) },
                )
            }
        }
    }
}

/**
 * The CameraX preview surface.
 *
 * `PreviewView` with `COMPATIBLE` scaling rather than `CameraXViewfinder`: spike S12 picks between
 * them on a device, and until that runs this is the path that works on every API level the app
 * supports. The choice is recorded here so the swap is one line.
 */
@Composable
private fun ViewFinder(
    facade: CameraFacade,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onState: (CameraState) -> Unit,
    framePool: LumaPool,
    onFrame: (LumaImage) -> Unit,
    onCapture: () -> Unit,
    onLenses: (List<LensOption>, String?) -> Unit,
    onFocus: (Float, Float, Boolean) -> Unit,
    lensKey: String?,
    modifier: Modifier = Modifier,
    /** The barcode mode's larger analysis stream (1.7-08); changing it rebinds the camera. */
    highDetail: Boolean = false,
) {
    val previewLabel = stringResource(R.string.os_feature_camera_impl_cd_preview)
    val captureLabel = stringResource(R.string.os_feature_camera_impl_capture)
    val currentOnState by androidx.compose.runtime.rememberUpdatedState(onState)
    val currentOnFrame by androidx.compose.runtime.rememberUpdatedState(onFrame)
    val currentOnLenses by androidx.compose.runtime.rememberUpdatedState(onLenses)

    // The PreviewView the factory created, published outside composition.
    //
    // This is a plain holder rather than a Compose state, and the distinction is the whole bug.
    // `AndroidView` runs its factory during *layout*, and a `mutableStateOf` written from there does not
    // reliably survive to trigger a `LaunchedEffect` keyed on it - so the effect never fired, `start()`
    // was never called, and the screen showed a black preview with no error and nothing in the log,
    // because nothing had failed. A holder plus an explicit trigger from the view's own attach callback
    // is the structure that actually runs.
    val holder = remember { PreviewViewHolder() }

    // The activity turns without being recreated, so a turn that changes the view's shape restarts the camera: the use
    // cases' rotation and the shared view port are fixed when they are bound, and the outline and the analysis crop
    // would otherwise keep the shape the camera opened in. The first shape the view takes is the one it opened in.
    var viewSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val wide: Boolean? = if (viewSize.width > 0 && viewSize.height > 0) viewSize.width > viewSize.height else null
    var turns by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val boundShape = remember { arrayOfNulls<Boolean>(1) }
    LaunchedEffect(wide) {
        val shape = wide ?: return@LaunchedEffect
        val before = boundShape[0]
        boundShape[0] = shape
        if (before != null && before != shape) turns++
    }
    // A half turn (landscape to the other landscape, portrait to upside down) keeps the view's shape, so the check above never
    // sees it, yet the use cases keep the rotation they were bound with: the analysis frames came upside down against the
    // preview, the outline was drawn mirrored through the middle of the screen, and the still was kept upside down. The
    // display's rotation is watched, and a half turn restarts the camera like a quarter turn does. A quarter turn changes the
    // shape as well and is left to the check above, so it does not restart the camera twice.
    val hostView = androidx.compose.ui.platform.LocalView.current
    val boundRotation = remember { intArrayOf(hostView.display?.rotation ?: 0) }
    androidx.compose.runtime.DisposableEffect(hostView) {
        val displays = hostView.context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as? android.hardware.display.DisplayManager
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                val display = hostView.display ?: return
                if (display.displayId != displayId) return
                val before = boundRotation[0]
                boundRotation[0] = display.rotation
                if (isHalfTurn(before, display.rotation)) turns++
            }
        }
        // A null handler delivers the changes on this (the main) thread's looper.
        displays?.registerDisplayListener(listener, null)
        onDispose { displays?.unregisterDisplayListener(listener) }
    }

    // The camera is let go when the viewfinder leaves the screen (a screen pushed over the camera, a revoked grant), so it
    // does not run and analyse under it; it starts again when the viewfinder comes back.
    androidx.compose.runtime.DisposableEffect(facade) {
        onDispose {
            facade.setFrameListener(null, null)
            facade.stop()
            currentOnState(CameraState.Idle)
        }
    }

    // Keyed on the lens as well: choosing another lens rebinds the camera, which is a restart.
    LaunchedEffect(holder, lensKey, highDetail, turns) {
        val view = holder.await() ?: return@LaunchedEffect
        // The crop the analysis frames take is the view's view port, which a view has only once it is laid out. Started before
        // that, the camera would analyse the whole sensor while the preview shows the cut picture, and the outline would sit off the page.
        snapshotFlow { viewSize }.first { it.width > 0 && it.height > 0 }
        facade.setHighDetailAnalysis(highDetail)
        currentOnState(CameraState.Starting)
        when (val result = facade.start(lifecycleOwner, view)) {
            is app.openscanner.feature.camera.impl.facade.CameraStartResult.Started -> {
                facade.setFrameListener(framePool) { frame -> currentOnFrame(frame) }
                currentOnLenses(result.lenses, result.activeLensId)
                currentOnState(
                    CameraState.Previewing(
                        sensorOrientationDegrees = result.sensorOrientationDegrees,
                        zoomRatio = 1f,
                        maxZoomRatio = result.maxZoomRatio,
                        torchAvailable = result.torchAvailable,
                    ),
                )
            }

            is app.openscanner.feature.camera.impl.facade.CameraStartResult.Failed -> {
                currentOnState(CameraState.Failed(result.reasonKey))
            }
        }
    }

    AndroidView(
        // The viewfinder carries a Capture action of its own, so a TalkBack user can take the picture from the
        // preview they are pointing without hunting for the shutter button beneath it (FR-CAP-005).
        modifier = modifier
            .onSizeChanged { viewSize = it }
            .pointerInput(Unit) {
                // A tap focuses and meters where the user points; a long press holds both there (FR-CAP-006).
                detectTapGestures(
                    onTap = { offset -> onFocus(offset.x / size.width, offset.y / size.height, false) },
                    onLongPress = { offset -> onFocus(offset.x / size.width, offset.y / size.height, true) },
                )
            }
            .semantics {
                contentDescription = previewLabel
                customActions = listOf(
                    CustomAccessibilityAction(captureLabel) {
                        onCapture()
                        true
                    },
                )
            },
        factory = { context ->
            PreviewView(context).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                // Bound first: PreviewView needs a surface provider, and `viewPort` is only meaningful
                // once the view knows which display it is on.
                holder.publish(this)
            }
        },
    )
}

/**
 * True when the display turned from [before] to [after] (`Surface.ROTATION_*`, quarter turns) by half a turn: the view keeps its
 * shape, so only the rotation says the camera must be bound again.
 */
internal fun isHalfTurn(before: Int, after: Int): Boolean = Math.floorMod(after - before, 4) == 2

/**
 * A one-shot hand-off of the view the factory created.
 *
 * A `CompletableDeferred` rather than a state, because the two sides run in different phases: the factory
 * publishes during layout and the effect awaits during composition. Whichever arrives second completes.
 */
private class PreviewViewHolder {
    private val deferred = kotlinx.coroutines.CompletableDeferred<androidx.camera.view.PreviewView?>()

    fun publish(view: androidx.camera.view.PreviewView) {
        if (!deferred.isCompleted) deferred.complete(view)
    }

    suspend fun await(): androidx.camera.view.PreviewView? = deferred.await()
}

/** A rule-of-thirds grid (FR-CAP-007). */
@Composable
private fun GridOverlay(modifier: Modifier = Modifier) {
    Box(modifier) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val stroke = GRID_STROKE.toPx()
            val color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.25f)
            for (i in 1..2) {
                val x = size.width * i / 3f
                val y = size.height * i / 3f
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(x, 0f),
                    end = androidx.compose.ui.geometry.Offset(x, size.height),
                    strokeWidth = stroke,
                )
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(0f, y),
                    end = androidx.compose.ui.geometry.Offset(size.width, y),
                    strokeWidth = stroke,
                )
            }
        }
    }
}

/** One message, no dialog: a failed capture must not interrupt a batch (FR-UX-005). */
@Composable
private fun CaptureErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.surfaceRaised)
            .padding(16.dp)
            // A failed shot or save is said aloud as it appears, not only shown: TalkBack does not find a banner it was not told of.
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, color = OsTheme.colors.ink, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        OsChip(
            text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
            onClick = onDismiss,
        )
    }
}

/**
 * The first-run camera explainer (FR-UX-012, plain language).
 *
 * It is shown instead of the viewfinder, so a user who declines sees why the app needs the camera
 * and how to change their mind, rather than an empty screen.
 */
@Composable
private fun CameraPermissionExplainer(
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(OsTheme.colors.background),
        contentAlignment = Alignment.Center,
    ) {
        OsEmptyState(
            title = stringResource(R.string.os_feature_camera_impl_permission_title),
            art = PaperCutArt.CAMERA,
            message = stringResource(R.string.os_feature_camera_impl_permission_message),
            action = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_camera_impl_permission_grant),
                        onClick = onRequest,
                    )
                    Spacer(Modifier.height(8.dp))
                    OsChip(
                        text = stringResource(R.string.os_feature_camera_impl_permission_settings),
                        onClick = onOpenSettings,
                    )
                }
            },
        )
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_close,
            ),
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(12.dp),
        )
    }
}

private fun openAppSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(
            android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", context.packageName, null),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * The session's own timestamp, which names the document the session writes into.
 *
 * The pattern is resolved per call rather than cached in a field: the user can change the system
 * language while the app is running, and a session named in the previous locale would be wrong.
 */
private fun sessionStamp(): String =
    app.openscanner.core.common.OsDates.dayMonthClock(java.time.ZonedDateTime.now(ZoneId.systemDefault()))

/**
 * The one instruction the viewfinder gives (FR-CAP-003), as a live region so TalkBack reads each change aloud
 * without the user having to find it (M1 1.4-14). Politely: a hint that changes every few frames must not
 * interrupt a sentence that is still being spoken.
 */
@Composable
private fun GuidanceChip(
    hint: Guidance.Hint,
    promptKey: String?,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    // A real problem with the picture (blur, light, movement) is said first; otherwise the mode says what it needs
    // next - "flip the card" is more useful than "ready for the next page" at the moment the front has been taken.
    // The detector's own short advice is said by GuidanceWords now; the chip keeps a mode's longer instruction, and
    // gives way to the big words while the picture has a problem.
    val problem = hint in PROBLEM_HINTS
    val text = if (problem) null else promptText(promptKey)
    if (!visible || text == null) return
    Text(
        text = text,
        color = CameraChrome.ink,
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
        modifier = modifier
            .cameraChrome(RoundedCornerShape(percent = 50))
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * Calm guidance (idea board 20): one or two big words in Mona Sans's widest cut over the viewfinder, easy to read at
 * arm's length, changing with a soft rise. When a page is taken the words say "Got it" in saffron for a moment.
 *
 * A screen reader hears the same advice through the polite live region below, in the fuller sentence.
 */
@Composable
private fun GuidanceWords(
    hint: Guidance.Hint,
    promptKey: String?,
    capturedCount: Int,
    capturing: Boolean,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    var gotIt by remember { mutableStateOf(false) }
    val last = remember { intArrayOf(capturedCount) }
    // Only a page that follows a capture says "Got it"; a reopened document's pages loading do not.
    val armed = remember { booleanArrayOf(false) }
    if (capturing) armed[0] = true
    LaunchedEffect(capturedCount) {
        val added = capturedCount > last[0]
        last[0] = capturedCount
        if (added && armed[0]) {
            armed[0] = false
            gotIt = true
            // Reset in a finally: a count change within the delay (a page deleted from the tray) cancels this effect, and
            // that must not leave "Got it" on the viewfinder.
            try {
                kotlinx.coroutines.delay(GOT_IT_MILLIS)
            } finally {
                gotIt = false
            }
        }
    }
    // A mode with its own instruction keeps the chip; the big words then speak only for a problem with the picture.
    val showHint = hint in PROBLEM_HINTS || promptText(promptKey) == null
    val word = when {
        !visible -> null
        gotIt -> stringResource(R.string.os_feature_camera_impl_word_got_it)
        showHint -> hintWord(hint)
        else -> null
    }
    val sentence = if (gotIt || !showHint) null else hintText(hint)
    val accent = OsTheme.colors.accentFill
    val ink = CameraChrome.ink
    val moving = OsTheme.motion.animationsEnabled
    val style = OsTheme.type.hero.copy(
        fontSize = 30.sp,
        lineHeight = 34.sp,
        shadow = androidx.compose.ui.graphics.Shadow(
            color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f),
            blurRadius = 24f,
        ),
    )
    androidx.compose.animation.AnimatedContent(
        targetState = word to gotIt,
        transitionSpec = {
            if (moving) {
                (
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(260)) +
                        androidx.compose.animation.slideInVertically { it / 4 }
                ) togetherWith (
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200)) +
                        androidx.compose.animation.slideOutVertically { -it / 4 }
                )
            } else {
                androidx.compose.animation.EnterTransition.None togetherWith
                    androidx.compose.animation.ExitTransition.None
            }
        },
        contentAlignment = Alignment.Center,
        label = "guidanceWords",
        modifier = modifier.semantics {
            if (sentence != null) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = sentence
            }
        },
    ) { (text, captured) ->
        if (text != null) {
            // On a soft dark pill: over a white page or a bright window the pale words with only a glow could not be read (critique
            // 2026-10-26). Half black keeps the large words above 3:1 on any scene and still lets the page show through.
            Text(
                text = text,
                color = if (captured) accent else ink,
                style = style,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = GUIDANCE_SCRIM_ALPHA))
                    .padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }
    }
}

/** The detector's advice in a word or two, for [GuidanceWords]. */
@Composable
private fun hintWord(hint: Guidance.Hint): String? = when (hint) {
    Guidance.Hint.NONE -> null
    Guidance.Hint.NO_PAGE -> stringResource(R.string.os_feature_camera_impl_word_no_page)
    Guidance.Hint.CENTER_PAGE -> stringResource(R.string.os_feature_camera_impl_word_center_page)
    Guidance.Hint.BLURRY -> stringResource(R.string.os_feature_camera_impl_word_hold_still)
    Guidance.Hint.TOO_DARK -> stringResource(R.string.os_feature_camera_impl_word_too_dark)
    Guidance.Hint.TOO_BRIGHT -> stringResource(R.string.os_feature_camera_impl_word_too_bright)
    Guidance.Hint.MOVING -> stringResource(R.string.os_feature_camera_impl_word_hold_still)
    Guidance.Hint.HOLD_STILL -> stringResource(R.string.os_feature_camera_impl_word_hold_still)
    Guidance.Hint.NEXT_PAGE -> stringResource(R.string.os_feature_camera_impl_word_next_page)
}

/** How dark the pill under the guidance words is. */
private const val GUIDANCE_SCRIM_ALPHA = 0.5f

/** How long "Got it" stays up after a page is taken. */
private const val GOT_IT_MILLIS = 900L

private val PROBLEM_HINTS = setOf(
    Guidance.Hint.BLURRY,
    Guidance.Hint.TOO_DARK,
    Guidance.Hint.TOO_BRIGHT,
    Guidance.Hint.MOVING,
)

/** The mode's own instruction, from the key the mode gave; a key this build has no wording for says nothing. */
@Composable
private fun promptText(key: String?): String? = when (key) {
    "idcard_front" -> stringResource(R.string.os_feature_camera_impl_prompt_idcard_front)
    "idcard_flip" -> stringResource(R.string.os_feature_camera_impl_prompt_idcard_flip)
    "receipt_whole" -> stringResource(R.string.os_feature_camera_impl_prompt_receipt)
    "businesscard_fit" -> stringResource(R.string.os_feature_camera_impl_prompt_businesscard)
    "passport_page" -> stringResource(R.string.os_feature_camera_impl_prompt_passport)
    "passport_no_zone" -> stringResource(R.string.os_feature_camera_impl_prompt_passport_no_zone)
    "handsfree_turn" -> stringResource(R.string.os_feature_camera_impl_prompt_handsfree)
    "duplicate_skipped" -> stringResource(R.string.os_feature_camera_impl_prompt_duplicate)
    "duplex_fronts" -> stringResource(R.string.os_feature_camera_impl_prompt_duplex_fronts)
    "duplex_backs" -> stringResource(R.string.os_feature_camera_impl_prompt_duplex_backs)
    "duplex_backs_each" -> stringResource(R.string.os_feature_camera_impl_prompt_duplex_backs_each)
    "textgrab_point" -> stringResource(R.string.os_feature_camera_impl_prompt_textgrab)
    "table_flat" -> stringResource(R.string.os_feature_camera_impl_prompt_table)
    "evidence_hold" -> stringResource(R.string.os_feature_camera_impl_prompt_evidence)
    "photo_first" -> stringResource(R.string.os_feature_camera_impl_prompt_photo_first)
    "idphoto" -> stringResource(R.string.os_feature_camera_impl_prompt_idphoto)
    "long_first" -> stringResource(R.string.os_feature_camera_impl_prompt_long_first)
    "long_next" -> stringResource(R.string.os_feature_camera_impl_prompt_long_next)
    "photo_tilt" -> stringResource(R.string.os_feature_camera_impl_prompt_photo_tilt)
    "photo_done" -> stringResource(R.string.os_feature_camera_impl_prompt_photo_done)
    "barcode_point" -> stringResource(R.string.os_feature_camera_impl_prompt_barcode)
    else -> null
}

@Composable
private fun hintText(hint: Guidance.Hint): String? = when (hint) {
    Guidance.Hint.NONE -> null
    Guidance.Hint.NO_PAGE -> stringResource(R.string.os_feature_camera_impl_hint_no_page)
    Guidance.Hint.CENTER_PAGE -> stringResource(R.string.os_feature_camera_impl_hint_center_page)
    Guidance.Hint.BLURRY -> stringResource(R.string.os_feature_camera_impl_hint_blurry)
    Guidance.Hint.TOO_DARK -> stringResource(R.string.os_feature_camera_impl_hint_too_dark)
    Guidance.Hint.TOO_BRIGHT -> stringResource(R.string.os_feature_camera_impl_hint_too_bright)
    Guidance.Hint.MOVING -> stringResource(R.string.os_feature_camera_impl_hint_moving)
    Guidance.Hint.HOLD_STILL -> stringResource(R.string.os_feature_camera_impl_hint_hold_still)
    Guidance.Hint.NEXT_PAGE -> stringResource(R.string.os_feature_camera_impl_hint_next_page)
}

/**
 * What a screen reader hears while the user is pointing the phone (FR-CAP-005, M1 1.4-14).
 *
 * A sighted user sees the outline lock and the page land in the tray. This node says the same things: "Page
 * found", "Page lost" and "Page 3 captured", as a polite live region that is not drawn. The found/lost
 * announcements wait for the new state to hold for 600 ms first, because a detector that drops one frame would
 * otherwise have the user hearing "lost, found, lost, found" for as long as the page is at the edge of detection.
 */
@Composable
private fun AccessibilityStatus(state: CameraUiState, live: State<CameraLiveState>) {
    val found = stringResource(R.string.os_feature_camera_impl_page_found)
    val lost = stringResource(R.string.os_feature_camera_impl_page_lost)
    val captured = stringResource(R.string.os_feature_camera_impl_page_captured, state.pageCount)
    var message by remember { mutableStateOf("") }
    // Derived, so only a page found or lost recomposes this, not every frame's outline.
    val hasPage by remember(live) { derivedStateOf { live.value.detectedQuad != null } }
    val previewing = state.camera is CameraState.Previewing

    LaunchedEffect(hasPage, previewing) {
        if (!previewing) return@LaunchedEffect
        kotlinx.coroutines.delay(STATUS_SETTLE_MILLIS)
        message = if (hasPage) found else lost
    }
    // Only a page a capture added is announced: a delete or a reopened draft's pages loading change the count too.
    val lastCount = remember { intArrayOf(state.pageCount) }
    val armed = remember { booleanArrayOf(false) }
    if (state.capturing) armed[0] = true
    LaunchedEffect(state.pageCount) {
        val added = state.pageCount > lastCount[0]
        lastCount[0] = state.pageCount
        if (added && armed[0]) {
            armed[0] = false
            message = captured
        }
    }
    Box(
        Modifier
            .size(1.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = message
            },
    )
}

private const val STATUS_SETTLE_MILLIS = 600L

/**
 * The ring drawn where the user tapped to focus (FR-CAP-006). It shrinks onto the point and holds, solid when the
 * focus is locked; a new tap restarts it, which is what [FocusPoint.token] is for.
 */
@Composable
private fun FocusRing(point: FocusPoint?, modifier: Modifier = Modifier) {
    if (point == null) return
    val color = OsTheme.colors.onGlass
    val motion = OsTheme.motion.animationsEnabled
    val scale = remember(point.token) { androidx.compose.animation.core.Animatable(if (motion) 1.4f else 1f) }
    LaunchedEffect(point.token) {
        if (motion) scale.animateTo(1f, androidx.compose.animation.core.tween(durationMillis = FOCUS_MILLIS))
    }
    var visible by remember(point.token) { mutableStateOf(true) }
    LaunchedEffect(point.token) {
        if (!point.locked) {
            kotlinx.coroutines.delay(FOCUS_VISIBLE_MILLIS)
            visible = false
        }
    }
    if (!visible) return
    androidx.compose.foundation.Canvas(modifier.fillMaxSize()) {
        val center = androidx.compose.ui.geometry.Offset(point.x * size.width, point.y * size.height)
        drawCircle(
            color = color,
            radius = FOCUS_RADIUS.toPx() * scale.value,
            center = center,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = (if (point.locked) FOCUS_STROKE_LOCKED else FOCUS_STROKE).toPx(),
            ),
        )
    }
}

/**
 * The page outlines from the frame's [live] values (A1b-019): the only reader of the quads, so a new outline recomposes
 * this and nothing else.
 */
@Composable
private fun LiveQuadOverlay(live: State<CameraLiveState>) {
    val frame = live.value
    val otherQuads = remember(frame.detectedQuads) { frame.detectedQuads.drop(1) }
    QuadOverlay(
        quad = frame.detectedQuad,
        others = otherQuads,
        // No travelling frame while nothing is found: it ran under the controls, and the hint already says
        // the camera is looking. The outline appears with the page.
        searching = false,
        // The light closes round the page and the corners bracket once it is steady (idea board 17).
        locked = frame.guidance.readyToCapture,
    )
}

/**
 * A code Document mode saw in the picture (G-003): what it is in a few words, opened in the barcode sheet on a tap, and a
 * small button to hide it. It never covers the shutter and never stops a capture.
 */
@Composable
private fun NoticedCodeChip(
    code: app.openscanner.engine.barcode.BarcodeValue,
    onOpen: () -> Unit,
    onHide: () -> Unit,
) {
    val content = remember(code.text, code.symbology) {
        app.openscanner.engine.barcode.BarcodeContentParser.parse(code.text, code.symbology)
    }
    val label = when (content) {
        is app.openscanner.engine.barcode.BarcodeContent.Url -> {
            stringResource(
                R.string.os_feature_camera_impl_notice_link,
                app.openscanner.feature.camera.impl.barcode.browserHostOf(content),
            )
        }

        is app.openscanner.engine.barcode.BarcodeContent.WiFi -> {
            stringResource(R.string.os_feature_camera_impl_notice_wifi, content.ssid)
        }

        else -> {
            stringResource(R.string.os_feature_camera_impl_notice_code)
        }
    }
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(text = label, onClick = onOpen, leading = OsIcons.Qr)
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(R.string.os_feature_camera_impl_notice_hide),
            onClick = onHide,
        )
    }
}

/**
 * The level indicator (A1-008): a bubble in a chrome circle, whose dot sits in the middle while the phone is flat and moves toward
 * the high side as it leans. The tilt is read here, so a sensor reading redraws the indicator alone. A tap says what the dot means
 * for a few seconds.
 */
@Composable
private fun LevelIndicator(enabled: Boolean, modifier: Modifier = Modifier) {
    val tilt = rememberDeviceTilt(enabled = enabled)
    val label = stringResource(R.string.os_feature_camera_impl_level)
    // TalkBack hears the name, and when the phone leans, how far: "Level, 7 degrees off", or "Level" when flat.
    val reading = if (tilt.isLevel) {
        label
    } else {
        pluralStringResource(R.plurals.os_feature_camera_impl_level_tilted, tilt.degrees.roundToInt(), tilt.degrees.roundToInt())
    }
    var taps by remember { mutableIntStateOf(0) }
    var hintShown by remember { mutableStateOf(false) }
    LaunchedEffect(taps) {
        if (taps == 0) return@LaunchedEffect
        hintShown = true
        delay(LEVEL_HINT_MILLIS)
        hintShown = false
    }
    val (offsetX, offsetY) = tilt.bubbleOffset()
    Column(modifier, horizontalAlignment = Alignment.End) {
        Box(
            Modifier
                .size(44.dp)
                .cameraChrome(androidx.compose.foundation.shape.CircleShape)
                .clickable(role = Role.Button, onClick = { taps += 1 })
                .semantics { contentDescription = reading },
            contentAlignment = Alignment.Center,
        ) {
            LevelBubble(
                offsetX = offsetX,
                offsetY = offsetY,
                levelled = tilt.isLevel,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (hintShown) {
            Text(
                text = stringResource(R.string.os_feature_camera_impl_level_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                // The whole sentence: it takes three lines at 220 dp, and two cut it after "when" (D5-035).
                modifier = Modifier
                    .padding(top = 6.dp)
                    .widthIn(max = 220.dp)
                    .cameraChrome(RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

private const val LEVEL_HINT_MILLIS = 3_000L

/** The folder, under the app's private files, where a draft's camera view is kept (see [DraftViewStore]). */
private const val DRAFT_VIEWS_DIR = "camera-drafts"

private const val FOCUS_MILLIS = 220
private const val FOCUS_VISIBLE_MILLIS = 1_200L

/** The focus ring's size, in density-independent units so it is the same size on every screen. */
private val FOCUS_RADIUS = 22.dp
private val FOCUS_STROKE = 1.25.dp
private val FOCUS_STROKE_LOCKED = 2.5.dp

/** The rule-of-thirds lines: a hairline on every screen. */
private val GRID_STROKE = 0.5.dp

/**
 * The camera is always dark (PRD 12), whatever the rest of the app is set to: a light viewfinder chrome over a live
 * picture washes the picture out and makes the controls compete with the page. The user's glass tier and reduce-motion
 * choices still apply, because those are about the device and the person, not about the colour of the room.
 */
@Composable
private fun CameraTheme(content: @Composable () -> Unit) {
    OpenScannerThemeForced(
        dark = true,
        glassTier = OsTheme.spec.glass.tier,
        reduceMotion = !OsTheme.motion.animationsEnabled,
        content = content,
    )
}

/** Below this share of the glare gone, the person is told that some is left in every shot. */
private const val GLARE_LEFT_BELOW = 0.6f
private const val PERCENT = 100

/**
 * The question closing the camera asks when this session took pages (C1, D5): save them, or send them to Trash. Keep scanning
 * is the safe answer, and Back, a drag or a scrim tap mean it too.
 */
@Composable
private fun CloseWithPagesSheet(
    pages: Int,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepScanning: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onKeepScanning,
        title = stringResource(R.string.os_feature_camera_impl_close_title),
        subtitle = pluralStringResource(R.plurals.os_feature_camera_impl_close_body, pages, pages),
    ) {
        OsPrimaryButton(
            text = pluralStringResource(R.plurals.os_feature_camera_impl_close_save, pages, pages),
            onClick = onSave,
            modifier = Modifier.fillMaxWidth(),
        )
        OsSecondaryButton(
            text = pluralStringResource(R.plurals.os_feature_camera_impl_close_discard, pages, pages),
            onClick = onDiscard,
            modifier = Modifier.fillMaxWidth(),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_camera_impl_keep_scanning),
            onClick = onKeepScanning,
        )
    }
}
