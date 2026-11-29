// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppContainer
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.R
import app.openscanner.app.ScanShortcuts
import app.openscanner.core.common.FailureNotices
import app.openscanner.core.designsystem.component.DockFade
import app.openscanner.core.designsystem.component.DockFadeHeight
import app.openscanner.core.designsystem.component.LocalTextFieldFocus
import app.openscanner.core.designsystem.component.OrbMode
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.component.TextFieldFocus
import app.openscanner.core.designsystem.component.rememberOrbFanState
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.ProvideTiltLight
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.motion.LocalOsSharedTransitionScope
import app.openscanner.core.designsystem.motion.LocalOsVisibilityScope
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.work.WorkCounts
import app.openscanner.core.domain.work.WorkItem
import app.openscanner.core.domain.work.WorkLedger
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DockDestination
import app.openscanner.core.navigation.DockHold
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.LocalDockHold
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.ReturnRoute
import app.openscanner.core.navigation.dockDestination
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.LocalScanIconControl
import app.openscanner.core.ui.LocalSnackbarHostState
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.core.ui.ScanIconControl
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.adaptive.ProvideOsWindowSize
import app.openscanner.core.ui.keyboard.LocalShortcutDispatcher
import app.openscanner.core.ui.keyboard.OnShortcut
import app.openscanner.core.ui.keyboard.OsShortcut
import app.openscanner.feature.applock.impl.AppLockGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

/**
 * The app shell: the navigation host, the floating dock and the Scan orb.
 *
 * The dock has four stops and the orb between two of them (Milestone R, N2): Library, Find, the orb, Tools, Settings. The orb sits
 * above the bar so a one-handed user can reach it (FR-UX-004). The dock is the only glass surface on a browsing screen, well inside
 * the 3-4 surface budget in ADR 6.
 *
 * The shell also installs the app's one snackbar queue and binds the navigator, so a feature can navigate and show an undo without
 * knowing about the shell. Every feature is constructed here, which is the one place allowed to know them all.
 */
@Composable
fun OpenScannerShell(
    container: AppContainer,
    backStack: NavBackStack<NavKey>,
    modifier: Modifier = Modifier,
    /** False for a host that is not the library's (the scan-for-result activity has no dock; M1 1.13-05). */
    showDock: Boolean = true,
) {
    // The window's size and folding posture are read once, here, and every screen below reads them through
    // `LocalOsWindowSize` (FR-UX-008).
    ProvideOsWindowSize {
        ShellFrame(container = container, backStack = backStack, modifier = modifier, showDock = showDock)
    }
}

@Composable
private fun ShellFrame(
    container: AppContainer,
    backStack: NavBackStack<NavKey>,
    modifier: Modifier,
    showDock: Boolean,
) {
    val glassState = rememberGlassState()
    val context = LocalContext.current
    val scanIcon = remember(context) {
        object : ScanIconControl {
            override fun isEnabled() = ScanShortcuts.isScanIconEnabled(context)

            override fun setEnabled(enabled: Boolean) = ScanShortcuts.setScanIconEnabled(context, enabled)
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val undoHost = rememberUndoHost(snackbarHostState)
    // How far the dock reaches above the navigation bar: the first-frame fallback until ShellDock measures it (see there).
    var dockClearance by remember { mutableStateOf(DOCK_CLEARANCE_FALLBACK) }
    // On a rail there is no dock to clear, but the work chip stands at the bottom centre and a list must scroll clear of it (R15b-001).
    var railChipClearance by remember { mutableStateOf(0.dp) }
    // A background task that failed (A14-007) reports into FailureNotices, and nothing else collects it. Each notice is said once, in the
    // same snackbar queue as the undo, so a failed save is never silent. Notices wait in the channel until this collector is there.
    val failedMessage = stringResource(R.string.shell_background_failed)
    LaunchedEffect(snackbarHostState) {
        FailureNotices.notices.collect { snackbarHostState.showSnackbar(failedMessage) }
    }
    // On a medium or expanded window a detail keeps its list's destination highlighted (FR-UX-008).
    val wide = LocalOsWindowSize.current.width != OsWindowClass.COMPACT
    val active = backStack.toList().dockDestination(wide)

    // The navigator is app-scoped and the back stack belongs to the composition; binding them here
    // is what lets a feature navigate without holding a reference to either.
    // Another host (the scan-for-result activity) takes the navigator while it is in front, so this one takes it back on every
    // resume, not only when it is composed. Detaching is limited to this stack, so a finishing host cannot take it from the one
    // that is showing.
    DisposableEffect(backStack) {
        container.navigator.attach(backStack)
        onDispose { container.navigator.detach(backStack) }
    }
    LifecycleResumeEffect(backStack) {
        container.navigator.attach(backStack)
        onPauseOrDispose { }
    }

    // Read outside `remember`: `LocalContext.current` is a composable read, and the graph is a
    // process-lifetime singleton, so capturing it once per composition is correct and cheap.
    val application = LocalContext.current.applicationContext as OpenScannerApplication
    // Every background job, for the work chip and its sheet (Milestone R, P2). The ledger is the graph's one instance.
    val workLedger = remember(application) { application.graph.workLedgerAccessor }
    // The selection mode a screen asks the dock to yield for (R.4 fix). Read below to hide the dock; the library sets it.
    val dockHold = remember { DockHold() }
    // How many text fields hold focus (A13b-041). The counter is the activity's dispatcher's, which the shortcut router reads before it
    // answers Undo, Delete or Escape; without an activity the shell keeps its own.
    val fallbackTextFocus = remember { TextFieldFocus() }
    val textFocus = LocalShortcutDispatcher.current?.textFieldFocus ?: fallbackTextFocus

    // The shell's hardware shortcuts (FR-UX-008). The activity offers a chord here only when the focused view did not
    // use it (MainActivity.onKeyDown), and a claim is live only while the shell is composed.
    // The navigation chords belong to the library's shell. A host without a dock (the scan-for-result activity) would be sent
    // to the library or to Settings beside the caller's scanner, and Ctrl+1 there would cancel the request; Escape and Undo still
    // answer in every host.
    if (showDock) {
        OnShortcut(OsShortcut.SEARCH) {
            backStack.switchTo(DockDestination.FIND)
            true
        }
        OnShortcut(OsShortcut.NEW_SCAN) {
            if (backStack.lastOrNull() !is CameraRoute) backStack.openCamera(modeId = null)
            true
        }
        OnShortcut(OsShortcut.SETTINGS) {
            backStack.switchTo(DockDestination.SETTINGS)
            true
        }
        OnShortcut(OsShortcut.LIBRARY) {
            backStack.switchTo(DockDestination.LIBRARY)
            true
        }
    }
    OnShortcut(OsShortcut.UNDO) { undoHost.undoLast() }

    val installers = remember(container, application) {
        // **The application's one graph, not a fresh one.** Calling `createAppGraph(container)` here would
        // build a *second* graph, and every `@SingleIn(AppScope::class)` binding would then exist twice —
        // two navigators, two capture states, two views of the file store. The bindings happen to return the
        // same container instances today, so the bug would hide until a binding stopped delegating.
        //
        // Built lazily on this path rather than in `Application.onCreate`, per ADR-0008, so its cost stays
        // off the cold start (NFR-PERF-001).
        val contributed = application.graph.entryInstallers.sortedBy { it.order }
        appContainerEntryInstallers(container, contributed)
    }

    // The dock belongs to the browsing screens only: the four stops (design board, Milestone R N2). Every other screen (camera,
    // review, document, share, onboarding, the tools' workbenches) owns its bottom edge, and a dock drawn over it hid their primary
    // actions (the document's Share button sat under it).
    // A screen in a selection mode (the library's selection bar) takes the dock's place, so the dock steps aside while it holds (Milestone
    // R, R.4 fix): one floating bar at the bottom, never two.
    val dockVisible = showDock && active != null && active in DockDestination.barStops && !dockHold.held
    // On a wide window the dock is a vertical rail on the leading edge, so a detail pane keeps its bottom edge
    // (FR-UX-008).
    val rail = dockVisible && OsWindowLayout.usesRail(LocalOsWindowSize.current.width)
    // The camera is never paper (PRD 12): while it is on top, the bands the screens keep clear beside a side navigation bar or a
    // cutout are black, not a strip of paper beside the viewfinder (device pass D5-040).
    val cameraOnTop = backStack.lastOrNull() is CameraRoute

    // **The ViewModel factory, provided once for the whole app (1.1-19 step 5).** A screen cannot reach
    // the graph itself — `core:ui` may not depend on `app`, which owns it — so this is the seam: the
    // screens read `LocalViewModelFactory` and get the graph's factory without knowing where it came from.
    //
    // Taken from `application.graph`, the same instance the installers above use, for the reason the
    // one-graph Konsist rule exists: a second factory over a second graph would hand two screens two
    // different singletons, and every `@SingleIn(AppScope::class)` binding would exist twice.
    LocalViewModelFactoryProvider(factory = application.graph.metroViewModelFactory) {
        // One gravity listener for the whole app: the dock, the orb and every glass sheet catch the same light
        // (idea board 07).
        ProvideTiltLight {
            CompositionLocalProvider(
                LocalUndoHost provides undoHost,
                // Documents and pages can be dragged out of the app from any screen (FR-UX-014).
                LocalDragOutSource provides container.dragOutSource,
                LocalSnackbarHostState provides snackbarHostState,
                LocalScanIconControl provides scanIcon,
                LocalDockHold provides dockHold,
                LocalTextFieldFocus provides textFocus,
            ) {
                AppLockGate(lock = container.appLockController, modifier = modifier) {
                    Scaffold(
                        modifier = modifier.fillMaxSize(),
                        containerColor = OsTheme.colors.background,
                        contentColor = OsTheme.colors.ink,
                        // Above the dock where there is one, so an undo is never drawn over the orb and the tabs.
                        snackbarHost = {
                            OsSnackbarHost(
                                snackbarHostState,
                                // Clear of the navigation bar in every case: the scaffold takes no insets (below), so an undo was drawn under
                                // the system's back and home buttons. The dock stands on that same bar, so above it the clearance is
                                // measured from the bar's top, not from the screen's bottom edge.
                                // And above the keyboard while one is up (N1): the padding takes only what the keyboard covers
                                // beyond the navigation bar already padded for.
                                modifier = if (dockVisible && !rail) {
                                    Modifier.navigationBarsPadding().padding(bottom = dockClearance).imePadding()
                                } else {
                                    Modifier.navigationBarsPadding().imePadding()
                                },
                            )
                        },
                        // Edge to edge: every screen draws behind the system bars and pads its own controls clear of them.
                        // The scaffold's default insets lifted every screen above the navigation bar and left a strip of
                        // bare paper under the camera's sheet and the dock's fade.
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    ) { padding ->
                        // **The paper, and it is the app's bottom layer (1.2-02).** The design puts everything
                        // except the dock, the orb, the resume card and the camera controls flat on this texture,
                        // so it wraps the whole nav host rather than living in each screen: the first screen that
                        // forgot would be a different colour from its neighbour.
                        //
                        // Behind the `Scaffold`'s own `containerColor` rather than instead of it, because the
                        // scaffold paints the window background and the grain sits on top of that. The camera
                        // paints opaque black over its whole surface, which is how PRD §12's "the viewfinder is
                        // never paper" is satisfied without this having to know about the camera.
                        PaperSurface {
                            // One shared-transition host around the screens and the dock, so the Scan orb can travel from
                            // the dock into the camera as its shutter (idea board 18) and a cover can grow out of its
                            // library card (idea board 25).
                            SharedTransitionLayout(
                                Modifier
                                    .fillMaxSize()
                                    .then(if (cameraOnTop) Modifier.background(Color.Black) else Modifier)
                                    .padding(bottom = padding.calculateBottomPadding())
                                    // A phone on its side puts the navigation bar (and a cutout) at the left or right edge. The
                                    // paper runs under it, but the screens stop short of it: a detail pane's menu at the right
                                    // edge was drawn under the system's buttons.
                                    .windowInsetsPadding(
                                        WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                                            .only(WindowInsetsSides.Horizontal),
                                    ),
                            ) {
                                CompositionLocalProvider(LocalOsSharedTransitionScope provides this) {
                                    ShellBody(
                                        backStack = backStack,
                                        installers = installers,
                                        glassState = glassState,
                                        dockVisible = dockVisible,
                                        rail = rail,
                                        active = active,
                                        workLedger = workLedger,
                                        actionScope = container.applicationScope,
                                        dockClearance = dockClearance,
                                        onDockMeasured = { measured -> dockClearance = measured },
                                        railChipClearance = railChipClearance,
                                        onRailChipMeasured = { measured -> railChipClearance = measured },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The screens and, on the browsing screens, the dock over them.
 *
 * - Scrolling a list down slims the dock (Milestone R, N2): the bar goes from 56 to 52 dp and its labels fade; scrolling back up
 *   restores it. Under reduce motion the change is immediate. The shell watches the scroll through a nested-scroll connection, so no
 *   screen has to report it.
 * - Holding the orb fans out the capture modes (idea board 10).
 * - The work chip stands on the dock while a job runs or has failed (P2), and a failure on a screen with no dock gets its own row above
 *   the screen (A13a-022, D5-007, D5-037). Neither covers a title or a control.
 */
@Composable
private fun ShellBody(
    backStack: NavBackStack<NavKey>,
    installers: List<EntryInstaller>,
    glassState: GlassState,
    dockVisible: Boolean,
    rail: Boolean,
    active: DockDestination?,
    workLedger: WorkLedger,
    actionScope: CoroutineScope,
    dockClearance: Dp,
    onDockMeasured: (Dp) -> Unit,
    railChipClearance: Dp,
    onRailChipMeasured: (Dp) -> Unit,
) {
    var slim by remember { mutableStateOf(false) }
    // A new destination always shows the whole dock.
    LaunchedEffect(active) { slim = false }
    val slimWatcher = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < -SLIM_THRESHOLD) {
                    slim = true
                } else if (consumed.y > SLIM_THRESHOLD || available.y > 0f) {
                    // Scrolling back up, or pulling at the top of the list: the bar comes back to its full height.
                    slim = false
                }
                return Offset.Zero
            }
        }
    }
    // The failures on the ledger, as a set: it changes only when a failure comes or goes, so a job's progress does not recompose the shell
    // (the dock reads the ledger's items in its own composable, for the same reason).
    val failureKeys by remember(workLedger) {
        workLedger.items.map { items -> failedKeysOf(items) }.distinctUntilChanged()
    }.collectAsState(initial = emptySet())
    // The failures the person has dismissed from the failed row (A13a-022). They stay on the work sheet until they are dealt with.
    // Saved with the screen: a failure outlives a rotation and the app being put away (its job stays on WorkManager's list), so a
    // dismissal that did not would bring the chip back each time.
    var dismissedFailures by rememberSaveable(stateSaver = FailureKeysSaver) { mutableStateOf(emptySet<String>()) }
    val unacknowledged = failureKeys - dismissedFailures
    // Both chips open the one sheet, so its state lives here, above them.
    var sheetOpen by remember { mutableStateOf(false) }
    // The camera and a return review are full-screen tasks of their own: the failed row stays off them.
    val top = backStack.lastOrNull()
    val cameraOrReview = top is CameraRoute || top is ReturnRoute
    val failedRowWanted = failedChipShows(dockShown = dockVisible, cameraOrReview = cameraOrReview, unacknowledged = unacknowledged.size)
    // The failed row is a message, so it leaves after the normal message time (DT2-029). It is not dismissed by that: the failure stays on the
    // chip and the sheet until the person deals with it, and the row stays away on the other screens until the failures change.
    var expiredFailures by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(unacknowledged, failedRowWanted) {
        if (failedRowWanted && unacknowledged.isNotEmpty()) {
            delay(FAILED_ROW_MILLIS)
            expiredFailures = unacknowledged
        }
    }
    val failedRow = failedRowWanted && !failedRowExpiredFor(unacknowledged, expiredFailures)

    // A failure on a screen with no dock (a document, a viewer) gets its own row under the status bar (A13a-022, D5-037): a failure is the
    // state the person must not miss, and a row above the screen covers no title or control. The running work does not take this row.
    Column(Modifier.fillMaxSize()) {
        if (failedRow) {
            FailedRow(
                failed = unacknowledged.size,
                glassState = glassState,
                onOpen = { sheetOpen = true },
                onDismiss = { dismissedFailures = dismissedFailures + unacknowledged },
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                // The row has taken the status bar's inset already, so the screen below it must not pad for that inset a second time.
                .then(if (failedRow) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
        ) {
            // The screens learn how far the bottom dock reaches over them (LocalDockClearance): none on a rail, and none where no dock is
            // drawn, so a screen never pads for a bar that is not there.
            val clearance = when {
                !dockVisible -> 0.dp
                rail -> railChipClearance
                else -> dockClearance
            }
            CompositionLocalProvider(LocalDockClearance provides clearance) {
                OpenScannerNavHost(
                    backStack = backStack,
                    installers = installers,
                    modifier = Modifier
                        .fillMaxSize()
                        // The rail takes the leading edge, so the screens and the list pane start beside it, not under it.
                        .then(if (rail) Modifier.padding(start = OsWindowLayout.RailWidth) else Modifier)
                        .nestedScroll(slimWatcher)
                        .glassSource(glassState),
                )
            }
            ShellDock(
                visible = dockVisible,
                rail = rail,
                active = active,
                slim = slim,
                backStack = backStack,
                glassState = glassState,
                workLedger = workLedger,
                dismissedFailures = dismissedFailures,
                onOpenSheet = { sheetOpen = true },
                onMeasured = onDockMeasured,
                onRailChipMeasured = onRailChipMeasured,
            )
        }
    }
    if (sheetOpen) {
        WorkSheet(
            ledger = workLedger,
            actionScope = actionScope,
            dismissed = dismissedFailures,
            onDismissFailure = { key -> dismissedFailures = dismissedFailures + key },
            onDismiss = { sheetOpen = false },
        )
    }
}

/**
 * The dock, the orb's fan and the work chip. They sit in their own composable on purpose: the bar's slim and label
 * animations and the fan's opening are read every frame, and read in [ShellBody] they recomposed the whole nav host with them.
 * The ledger's items are read here for the same reason, since a job's progress updates often. The sheet is opened from [onOpenSheet].
 */
@Composable
private fun ShellDock(
    visible: Boolean,
    rail: Boolean,
    active: DockDestination?,
    slim: Boolean,
    backStack: NavBackStack<NavKey>,
    glassState: GlassState,
    workLedger: WorkLedger,
    /** The failures the person has dismissed: the chip does not count them (DT2-029). */
    dismissedFailures: Set<String>,
    onOpenSheet: () -> Unit,
    onMeasured: (Dp) -> Unit,
    onRailChipMeasured: (Dp) -> Unit,
) {
    val fan = rememberOrbFanState()
    val modes = orbModes()
    val motion = OsTheme.motion
    val barHeight by animateDpAsState(
        targetValue = if (slim) DOCK_BAR_SLIM_HEIGHT else DOCK_BAR_HEIGHT,
        animationSpec = if (motion.animationsEnabled) spring(dampingRatio = 0.8f, stiffness = 420f) else snap(),
        label = "dockBar",
    )
    val labelAlpha by animateFloatAsState(
        targetValue = if (slim) 0f else 1f,
        animationSpec = if (motion.animationsEnabled) tween(motion.dockFadeMillis) else snap(),
        label = "dockLabels",
    )
    val density = LocalDensity.current
    // The window's width in pixels, converted to dp with the density (Configuration.screenWidthDp is the same width, read from the config).
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val labelsShown = dockLabelsShown(with(density) { windowWidthPx.toDp() }.value, density.fontScale)

    // The dock's real height, measured above the navigation bar (the screens pad for that bar themselves), and reported to the screens
    // through LocalDockClearance. A slimmed bar is 4 dp shorter, and a screen must not re-pad while its list scrolls, so only a bar at
    // rest is reported. The slim animation is not reported frame by frame either: the state changes once, when the bar settles.
    // The work chip sits inside this measured height, so a chip that appears or goes is reported too (R15b-001). The bar's target is what
    // settles: a bar that has slimmed is reported as its rest height, so the clearance does not change while a list scrolls.
    var dockHeightPx by remember { mutableIntStateOf(0) }
    val restingBar = if (slim) DOCK_BAR_SLIM_HEIGHT else DOCK_BAR_HEIGHT
    val barAtRest = abs((barHeight - restingBar).value) < 0.5f
    LaunchedEffect(barAtRest, dockHeightPx, slim) {
        if (barAtRest && dockHeightPx > 0) {
            onMeasured(restingDockClearance(with(density) { dockHeightPx.toDp() }, slim))
        }
    }
    // The ledger's items, read live: the chip counts them.
    val items: List<WorkItem> by workLedger.items.collectAsState(initial = emptyList())
    val counts = WorkCounts.of(itemsNotDismissed(items, dismissedFailures))

    // On a rail the chip is the only thing a list must clear: reported while it shows, and 0 once it is gone (R15b-001).
    var railChipPx by remember { mutableIntStateOf(0) }
    val railChipShown = rail && counts.showsChip
    LaunchedEffect(railChipShown, railChipPx) {
        onRailChipMeasured(
            if (railChipShown && railChipPx > 0) with(density) { railChipPx.toDp() } + RAIL_CHIP_CLEARANCE_AIR else 0.dp,
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(motion.dockFadeMillis)),
        exit = fadeOut(tween(motion.dockFadeMillis)),
        modifier = Modifier.fillMaxSize(),
    ) {
        CompositionLocalProvider(LocalOsVisibilityScope provides this) {
            Box(Modifier.fillMaxSize()) {
                // The fade behind the dock: content dissolves into the paper instead of sliding under the glass edge. A rail
                // has no bottom edge to fade into, so it draws none.
                // Measured from the screen's bottom edge, so it is the board's 120 dp plus the navigation bar the dock stands on: with
                // three-button navigation the 48 dp bar ate the lower part of the fade and rows met the glass unsoftened (N1).
                if (!rail) {
                    val bar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    DockFade(Modifier.align(Alignment.BottomCenter), height = DockFadeHeight + bar, base = bar)
                }
                // The scrim behind the open fan.
                if (fan.openFraction > 0f) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = fan.openFraction }
                            .background(OsTheme.colors.scrim),
                    )
                }
                if (rail) {
                    DockRail(
                        active = active,
                        onSelect = { destination -> backStack.switchTo(destination) },
                        glassState = glassState,
                        labelAlpha = labelAlpha,
                        labelsShown = labelsShown,
                        // The bar steps aside while the fan is open, so its stops never sit under the modes.
                        tuck = fan.openFraction.coerceIn(0f, 1f),
                        fan = fan,
                        modes = modes,
                        onPickMode = { mode -> backStack.openCamera(mode.id) },
                        // Between the status bar and the navigation bar: on a phone on its side the bar ran under the clock (D5-040).
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxHeight()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    )
                } else {
                    // The work chip stands on the dock, above the bar and clear of the orb (D5-007). The measured height is the chip and
                    // the dock together, so the screens and the snackbar pad for both (LocalDockClearance).
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            // Inside the navigation bar's padding, so the measured height is the dock's own plus the chip.
                            .onSizeChanged { dockHeightPx = it.height }
                            // Level with the paper's gutter on each side.
                            .padding(horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Only while a job runs or has failed, and never in the camera or a full-screen viewer (no dock there).
                        if (counts.showsChip) {
                            WorkChip(
                                counts = counts,
                                ring = workChipRing(items),
                                glassState = glassState,
                                onOpen = onOpenSheet,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        // The dock adds 24dp of its own above and below the bar, so its shadow and the orb have room inside the cut-out layer.
                        Dock(
                            active = active,
                            onSelect = { destination -> backStack.switchTo(destination) },
                            glassState = glassState,
                            barHeight = barHeight,
                            labelAlpha = labelAlpha,
                            labelsShown = labelsShown,
                            // The bar steps aside while the fan is open, so the lower beads never sit on its stops.
                            tuck = fan.openFraction.coerceIn(0f, 1f),
                            fan = fan,
                            modes = modes,
                            onPickMode = { mode -> backStack.openCamera(mode.id) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                // On a wide window the dock is a rail with no bar at the bottom, so the chip sits at the bottom centre instead. It reserves no
                // room for the screens (the rail gives them none), so it is the one place a list can scroll under the chip.
                if (rail && counts.showsChip) {
                    WorkChip(
                        counts = counts,
                        ring = workChipRing(items),
                        glassState = glassState,
                        onOpen = onOpenSheet,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .onSizeChanged { railChipPx = it.height }
                            .padding(bottom = 16.dp),
                    )
                }
            }
        }
    }
}

/** The modes the orb fans out, in the camera carousel's order: Receipt, ID card, Document, Book, QR and barcode (Milestone R, C1). */
@Composable
private fun orbModes(): List<OrbMode> {
    val document = stringResource(R.string.orb_mode_document)
    val receipt = stringResource(R.string.orb_mode_receipt)
    val idCard = stringResource(R.string.orb_mode_idcard)
    val book = stringResource(R.string.orb_mode_book)
    val qr = stringResource(R.string.orb_mode_qr)
    return remember(document, receipt, idCard, book, qr) {
        listOf(
            OrbMode("receipt", receipt, OsIcons.Receipt),
            OrbMode("idcard", idCard, OsIcons.IdCard),
            OrbMode("document", document, OsIcons.Page),
            OrbMode("book", book, OsIcons.Book),
            OrbMode("barcode", qr, OsIcons.Qr),
        )
    }
}

/** Opens the camera in [modeId] from a browsing screen, as the orb does: the library stays underneath. */
private fun NavBackStack<NavKey>.openCamera(modeId: String?) {
    clear()
    add(LibraryRoute)
    add(CameraRoute(modeId = modeId))
}

/**
 * Top-level destinations keep the stack at [Library, route], so back always returns to the library
 * and never walks through every tab the user visited.
 */
private fun NavBackStack<NavKey>.switchTo(destination: DockDestination) {
    val route = destination.route
    if (lastOrNull() == route) return
    clear()
    add(LibraryRoute)
    if (route != LibraryRoute) add(route)
}

/**
 * A little air above the dock's own height, added to the measured height (A13b-050). The screens are told the sum through
 * [LocalDockClearance], and an undo sits that high while the dock shows.
 */
private val DOCK_CLEARANCE_AIR = 8.dp

/**
 * How far the dock reaches above the navigation bar before it has been measured: the bar at rest and its 24 dp above and below (for the
 * orb and the shadow), which is 104 dp, and the air. The measured value replaces it on the first resting layout, so this is only the
 * first frame's figure (A13b-050, A11a-021).
 */
private val DOCK_CLEARANCE_FALLBACK = 112.dp

// How far a list must move in one go before the dock slims or comes back, in pixels: a nudge does nothing.

/** Keeps the dismissed failures' ledger keys across a rotation and a return from the background. */
private val FailureKeysSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

private const val SLIM_THRESHOLD = 6f

/** How long the failed row stays on a screen with no dock: the normal message time, as an undo's window (DT2-029). */
private const val FAILED_ROW_MILLIS = 8_000L

/** The gap a rail's work chip keeps above the navigation bar (its bottom padding), which the clearance has to include. */
private val RAIL_CHIP_CLEARANCE_AIR = 16.dp

/**
 * The clearance the screens pad by, given the dock's measured height (the bar, its 24 dp above and below, and the work chip when it shows).
 * A slimmed bar is 4 dp shorter than at rest, so the figure adds that back: the clearance is the same whether the list is slimmed or not,
 * and a list does not re-pad while it scrolls. Pure, so the rule is tested without a window (R15b-001).
 */
internal fun restingDockClearance(measuredDock: Dp, slim: Boolean): Dp =
    measuredDock + (if (slim) DOCK_BAR_HEIGHT - DOCK_BAR_SLIM_HEIGHT else 0.dp) + DOCK_CLEARANCE_AIR
