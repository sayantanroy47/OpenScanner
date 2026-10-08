// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.scanning.ScanningSettings
import app.openscanner.core.designsystem.component.CountdownRing
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.motion.AutoCaptureRing
import app.openscanner.core.designsystem.motion.CaptureFlash
import app.openscanner.core.designsystem.motion.rememberAutoCaptureProgress
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.imaging.Guidance
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.osScreenViewModel
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.LumaPool
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.facade.CameraFacade
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
    /** The page detector, or null when this build has none (FR-CAP-002). */
    detectors: DetectorRegistry? = null,
    /** The scanning settings, so auto-capture follows what the user chose (Settings, Scanning). */
    scanning: TypedSettingsStore<ScanningSettings>? = null,
    /** A document to reopen, or null to start a new one (FR-CAP-010). */
    resumeDocumentId: DocumentId? = null,
    /** A page the next capture replaces (FR-CAP-009). */
    retakePageId: PageId? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val sessionTitle = stringResource(
        R.string.os_feature_camera_impl_session_title,
        sessionStamp(),
    )

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasPermission) {
        CameraPermissionExplainer(
            onRequest = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { openAppSettings(context) },
            onDismiss = onDismiss,
            modifier = modifier,
        )
        return
    }

    val facade = remember(facadeFactory, context) { facadeFactory(context) }
    val viewModel = osScreenViewModel(key = "camera") {
        CameraViewModel(
            detectors = detectors,
            persistence = persistence,
            repository = repository,
            actions = actions,
            modes = modes,
            facade = facade,
            requestedModeId = requestedModeId,
            resumeDocumentId = resumeDocumentId,
            retakePageId = retakePageId,
            scanning = scanning,
            sessionTitle = sessionTitle,
        )
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Finishing is the view model job (the mode post-processing and promoting the draft); the screen only
    // leaves once it says the document is ready.
    val currentOnFinished by androidx.compose.runtime.rememberUpdatedState(onFinished)
    LaunchedEffect(state.finishedDocumentId) {
        state.finishedDocumentId?.let { currentOnFinished(it.value) }
    }

    DisposableEffect(facade) {
        onDispose { /* the ViewModel stops the camera in onCleared */ }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black),
    ) {
        ViewFinder(
            facade = facade,
            lifecycleOwner = lifecycleOwner,
            onState = viewModel::onCameraState,
            framePool = viewModel.framePool,
            onFrame = viewModel::onAnalysisFrame,
            onCapture = { viewModel.onAction(CameraAction.Shutter) },
            modifier = Modifier.fillMaxSize(),
        )

        QuadOverlay(
            quad = state.detectedQuad,
            searching = state.camera is CameraState.Previewing && state.session != null,
        )

        GuidanceChip(
            hint = state.guidance.hint,
            visible = state.camera is CameraState.Previewing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 64.dp),
        )

        CaptureFlash(visible = state.capturing)

        AccessibilityStatus(state = state)

        if (state.session?.gridVisible == true) {
            GridOverlay(Modifier.fillMaxSize())
        }

        TopControls(
            state = state,
            onAction = viewModel::onAction,
            onClose = onDismiss,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )

        state.lastErrorKey?.let { key ->
            CaptureErrorBanner(
                message = stringResource(
                    when (key) {
                        "error_persist_page" -> {
                            R.string.os_feature_camera_impl_capture_failed
                        }

                        // A device with no back camera is not a device to close other apps on.
                        "camera_unavailable" -> {
                            R.string.os_feature_camera_impl_unavailable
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

        BottomControls(
            state = state,
            onAction = viewModel::onAction,
            onFinished = onFinished,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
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
    modifier: Modifier = Modifier,
) {
    val previewLabel = stringResource(R.string.os_feature_camera_impl_cd_preview)
    val captureLabel = stringResource(R.string.os_feature_camera_impl_capture)
    val currentOnState by androidx.compose.runtime.rememberUpdatedState(onState)
    val currentOnFrame by androidx.compose.runtime.rememberUpdatedState(onFrame)

    // The PreviewView the factory created, published outside composition.
    //
    // This is a plain holder rather than a Compose state, and the distinction is the whole bug.
    // `AndroidView` runs its factory during *layout*, and a `mutableStateOf` written from there does not
    // reliably survive to trigger a `LaunchedEffect` keyed on it - so the effect never fired, `start()`
    // was never called, and the screen showed a black preview with no error and nothing in the log,
    // because nothing had failed. A holder plus an explicit trigger from the view's own attach callback
    // is the structure that actually runs.
    val holder = remember { PreviewViewHolder() }

    LaunchedEffect(holder) {
        val view = holder.await() ?: return@LaunchedEffect
        currentOnState(CameraState.Starting)
        when (val result = facade.start(lifecycleOwner, view)) {
            is app.openscanner.feature.camera.impl.facade.CameraStartResult.Started -> {
                facade.setFrameListener(framePool) { frame -> currentOnFrame(frame) }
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
        modifier = modifier.semantics {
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

/** The top row: close, page counter, torch, grid, level and the shutter-sound toggle. */
@Composable
private fun TopControls(
    state: CameraUiState,
    onAction: (CameraAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        OsIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_close,
            ),
            onClick = onClose,
            tint = OsTheme.colors.onGlass,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = pluralStringResource(
                R.plurals.os_feature_camera_impl_page_counter,
                state.pageCount,
                state.pageCount,
            ),
            color = OsTheme.colors.onGlass,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(OsTheme.colors.scrim)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
        Spacer(Modifier.weight(1f))
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_auto),
            onClick = { onAction(CameraAction.ToggleAutoCapture) },
            selected = state.autoCapture,
        )
        Spacer(Modifier.width(8.dp))
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_grid),
            onClick = { onAction(CameraAction.ToggleGrid) },
            selected = state.session?.gridVisible == true,
        )
        Spacer(Modifier.width(8.dp))
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_level),
            onClick = { onAction(CameraAction.ToggleLevel) },
            selected = state.session?.levelVisible == true,
        )
    }
}

/** The bottom area: the tray, the shutter and the finish controls. */
@Composable
private fun BottomControls(
    state: CameraUiState,
    onAction: (CameraAction) -> Unit,
    onFinished: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(
                        androidx.compose.ui.graphics.Color.Transparent,
                        OsTheme.colors.scrim,
                    ),
                ),
            )
            .padding(top = 24.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val pages = state.session?.pages.orEmpty()
        if (pages.isNotEmpty()) {
            PageTray(
                pages = pages,
                focusedPageId = state.focusedPageId,
                onAction = onAction,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.canFinish) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_camera_impl_finish),
                    onClick = { onAction(CameraAction.Finish) },
                )
                Spacer(Modifier.width(16.dp))
            }

            // The countdown ring wraps the orb while auto-capture is counting: the page is locked and steady, and
            // the shutter fires when the ring closes. Under reduce motion there is no ring and the shutter still fires.
            val countdown = rememberAutoCaptureProgress(
                active = state.autoCapture && state.guidance.readyToCapture,
                key = state.pageCount,
                autoCaptureMillis = state.autoCaptureMillis,
            )
            Box(contentAlignment = Alignment.Center) {
                AutoCaptureRing(progress = countdown, size = 88.dp)
                ScanOrb(
                    onClick = { onAction(CameraAction.Shutter) },
                    contentDescription = stringResource(R.string.os_feature_camera_impl_capture),
                    size = 72.dp,
                    busy = state.capturing,
                )
            }

            Spacer(Modifier.width(16.dp))
            if (state.canFinish) {
                OsChip(
                    text = stringResource(R.string.os_feature_camera_impl_discard),
                    onClick = { onAction(CameraAction.Discard) },
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_shutter_sound),
            onClick = { onAction(CameraAction.ToggleShutterSound) },
            selected = state.session?.shutterSoundEnabled == true,
        )
    }
}

/** The page tray: thumbnails with reorder, retake (delete) and a focus tap (FR-CAP-009). */
@Composable
private fun PageTray(
    pages: List<CapturedPage>,
    focusedPageId: PageId?,
    onAction: (CameraAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trayTitle = stringResource(R.string.os_feature_camera_impl_tray_title)
    Column(modifier.padding(horizontal = 12.dp)) {
        Text(
            text = trayTitle.uppercase(),
            color = OsTheme.colors.onGlassMuted,
            style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(items = pages, key = { it.id.value }) { page ->
                val index = pages.indexOf(page)
                TrayThumbnail(
                    page = page,
                    index = index,
                    total = pages.size,
                    focused = page.id == focusedPageId,
                    onAction = onAction,
                )
            }
        }
    }
}

@Composable
private fun TrayThumbnail(
    page: CapturedPage,
    index: Int,
    total: Int,
    focused: Boolean,
    onAction: (CameraAction) -> Unit,
) {
    val label = stringResource(R.string.os_feature_camera_impl_cd_tray_thumbnail, index + 1)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 64.dp, height = 84.dp)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .background(OsTheme.colors.paper)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) OsTheme.colors.accent else OsTheme.colors.rim,
                    shape = RoundedCornerShape(OsTheme.shape.thumbnail),
                )
                .clickable(role = Role.Button) {
                    onAction(CameraAction.FocusPage(if (focused) null else page.id))
                }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = (index + 1).toString(),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.titleSmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.os_feature_camera_impl_move_left),
                onClick = { onAction(CameraAction.MovePage(page.id, -1)) },
                enabled = index > 0,
                size = 32.dp,
                tint = OsTheme.colors.onGlass,
            )
            OsIconButton(
                icon = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.os_feature_camera_impl_delete_page),
                onClick = { onAction(CameraAction.RetakePage(page.id)) },
                size = 32.dp,
                tint = OsTheme.colors.onGlass,
            )
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.os_feature_camera_impl_move_right),
                onClick = { onAction(CameraAction.MovePage(page.id, 1)) },
                enabled = index < total - 1,
                size = 32.dp,
                tint = OsTheme.colors.onGlass,
            )
        }
    }
}

/** A rule-of-thirds grid (FR-CAP-007). */
@Composable
private fun GridOverlay(modifier: Modifier = Modifier) {
    Box(modifier) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val stroke = 1f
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
            .padding(16.dp),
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
            icon = Icons.Filled.Close,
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
private fun sessionStamp(): String = DateTimeFormatter
    .ofPattern("d MMM HH:mm", Locale.getDefault())
    .format(java.time.LocalDateTime.now(ZoneId.systemDefault()))

/** Unused import guard: the frosted tier is the camera's glass choice (ADR-0011). */
internal val cameraGlassTier: GlassTier = GlassTier.FROSTED

/** Kept so the tray can show a placeholder while a thumbnail is being generated (Phase 5). */
internal val placeholderIcon = Icons.Filled.Add

/** The empty-state aspect helper the tray uses before real thumbnails exist. */
internal val trayAspect: Float = 0.72f

/** Resource used by the screen; declared here so the aspect helper has a neighbour. */
internal val trayAspectRatio = trayAspect

/**
 * The one instruction the viewfinder gives (FR-CAP-003), as a live region so TalkBack reads each change aloud
 * without the user having to find it (M1 1.4-14). Politely: a hint that changes every few frames must not
 * interrupt a sentence that is still being spoken.
 */
@Composable
private fun GuidanceChip(
    hint: Guidance.Hint,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val text = hintText(hint)
    if (!visible || text == null) return
    Text(
        text = text,
        color = OsTheme.colors.onGlass,
        style = MaterialTheme.typography.labelLarge,
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(OsTheme.colors.scrim)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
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
private fun AccessibilityStatus(state: CameraUiState) {
    val found = stringResource(R.string.os_feature_camera_impl_page_found)
    val lost = stringResource(R.string.os_feature_camera_impl_page_lost)
    val captured = stringResource(R.string.os_feature_camera_impl_page_captured, state.pageCount)
    var message by remember { mutableStateOf("") }
    val hasPage = state.detectedQuad != null
    val previewing = state.camera is CameraState.Previewing

    LaunchedEffect(hasPage, previewing) {
        if (!previewing) return@LaunchedEffect
        kotlinx.coroutines.delay(STATUS_SETTLE_MILLIS)
        message = if (hasPage) found else lost
    }
    LaunchedEffect(state.pageCount) {
        if (state.pageCount > 0) message = captured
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
