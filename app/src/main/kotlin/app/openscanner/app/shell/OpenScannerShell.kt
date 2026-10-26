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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppContainer
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.R
import app.openscanner.app.ScanShortcuts
import app.openscanner.core.designsystem.component.DockFade
import app.openscanner.core.designsystem.component.OrbMode
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.component.rememberOrbFanState
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.ProvideTiltLight
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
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
import app.openscanner.core.navigation.dockDestination
import app.openscanner.core.ui.LocalScanIconControl
import app.openscanner.core.ui.LocalSnackbarHostState
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.core.ui.ScanIconControl
import app.openscanner.feature.applock.impl.AppLockGate
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.adaptive.ProvideOsWindowSize
import app.openscanner.core.ui.keyboard.OnShortcut
import app.openscanner.core.ui.keyboard.OsShortcut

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
                                // Without a dock, clear of the navigation bar: the scaffold takes no insets (below), so an undo on
                                // such a screen was drawn under the system's back and home buttons.
                                modifier = if (dockVisible && !rail) {
                                    Modifier.padding(bottom = DOCK_CLEARANCE)
                                } else {
                                    Modifier.navigationBarsPadding()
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
 * - Scrolling a list down slims the dock (Milestone R, N2): the bar goes from 56 to 44 dp and its labels fade; scrolling back up
 *   restores it. Under reduce motion the change is immediate. The shell watches the scroll through a nested-scroll connection, so no
 *   screen has to report it.
 * - Holding the orb fans out the capture modes (idea board 10).
 * - The work chip floats at the top of the dock tabs while anything runs or has failed (P2).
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
        animationSpec = if (motion.animationsEnabled) tween(DOCK_FADE_MILLIS) else snap(),
        label = "dockLabels",
    )
    val configuration = LocalConfiguration.current
    val labelsShown = dockLabelsShown(configuration.screenWidthDp.toFloat(), LocalDensity.current.fontScale)

    // The ledger's items, read live: the chip counts them and the sheet lists them.
    val items: List<WorkItem> by workLedger.items.collectAsState(initial = emptyList())
    val counts = WorkCounts.of(items)
    var sheetOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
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

        AnimatedVisibility(
            visible = dockVisible,
            enter = fadeIn(tween(DOCK_FADE_MILLIS)),
            exit = fadeOut(tween(DOCK_FADE_MILLIS)),
            modifier = Modifier.fillMaxSize(),
        ) {
            CompositionLocalProvider(LocalOsVisibilityScope provides this) {
                Box(Modifier.fillMaxSize()) {
                    // The fade behind the dock: content dissolves into the paper instead of sliding under the glass edge. A rail
                    // has no bottom edge to fade into, so it draws none.
                    if (!rail) DockFade(Modifier.align(Alignment.BottomCenter))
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
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .navigationBarsPadding(),
                        )
                    } else {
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
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                // Level with the paper's gutter on each side; the dock adds 24dp of its own above and below the bar so
                                // its shadow has room inside the cut-out layer.
                                .padding(horizontal = 16.dp),
                        )
                    }
                    // Floats at the top of the dock tabs only: never in the camera or a full-screen viewer, and clear of the orb.
                    if (counts.showsChip) {
                        WorkChip(
                            counts = counts,
                            ring = workChipRing(items),
                            glassState = glassState,
                            onOpen = { sheetOpen = true },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 8.dp),
                        )
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        WorkSheet(
            items = items,
            ledger = workLedger,
            onDismiss = { sheetOpen = false },
        )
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

/** How far an undo sits above the bottom while the dock shows: the dock and its orb, and a little air. */
private val DOCK_CLEARANCE = 112.dp

/** How far a list must move in one go before the dock slims or comes back, in pixels: a nudge does nothing. */
private const val SLIM_THRESHOLD = 6f

/** The dock's own fade as the camera takes over; the orb itself travels as a shared element. */
private const val DOCK_FADE_MILLIS = 260
