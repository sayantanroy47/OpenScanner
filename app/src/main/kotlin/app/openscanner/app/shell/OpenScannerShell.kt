// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppContainer
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.R
import app.openscanner.app.ScanShortcuts
import app.openscanner.core.designsystem.component.OrbFanState
import app.openscanner.core.designsystem.component.OrbMode
import app.openscanner.core.designsystem.component.OrbModeFan
import app.openscanner.core.designsystem.component.OsDockSlot
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.component.orbFan
import app.openscanner.core.designsystem.component.rememberOrbFanState
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.ProvideTiltLight
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.motion.LocalOsSharedTransitionScope
import app.openscanner.core.designsystem.motion.LocalOsVisibilityScope
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DockDestination
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.SearchRoute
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
 * The dock has exactly three slots and the orb sits above them so a one-handed user can reach it
 * (FR-UX-004). The dock is the only glass surface on a browsing screen, well inside the 3-4 surface
 * budget in ADR 6.
 *
 * The shell also installs the app's one snackbar queue and binds the navigator, so a feature can
 * navigate and show an undo without knowing about the shell. Every feature is constructed here,
 * which is the one place allowed to know them all.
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
    LaunchedEffect(backStack) { container.navigator.attach(backStack) }

    // The shell's hardware shortcuts (FR-UX-008). The activity offers a chord here only when the focused view did not
    // use it (MainActivity.onKeyDown), and a claim is live only while the shell is composed.
    OnShortcut(OsShortcut.SEARCH) {
        container.navigator.goTo(SearchRoute)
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
    OnShortcut(OsShortcut.UNDO) { undoHost.undoLast() }

    // Read outside `remember`: `LocalContext.current` is a composable read, and the graph is a
    // process-lifetime singleton, so capturing it once per composition is correct and cheap.
    val application = LocalContext.current.applicationContext as OpenScannerApplication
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

    // The dock belongs to the two browsing screens only (design board: Library, Settings). Every other
    // screen — camera, review, document, share, onboarding — owns its bottom edge, and a dock drawn over
    // it hid their primary actions (the document's Share button sat under it).
    val dockVisible = showDock && (active == DockDestination.LIBRARY || active == DockDestination.SETTINGS)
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
 * The screens and, on the two browsing screens, the dock over them.
 *
 * - Scrolling a list down tucks the dock's two stops into the orb and scrolling up brings them back (idea board 11).
 *   The shell watches the scroll through a nested-scroll connection, so no screen has to report it.
 * - Holding the orb fans out the capture modes (idea board 10).
 */
@Composable
private fun ShellBody(
    backStack: NavBackStack<NavKey>,
    installers: List<EntryInstaller>,
    glassState: GlassState,
    dockVisible: Boolean,
    rail: Boolean,
    active: DockDestination?,
) {
    var tucked by remember { mutableStateOf(false) }
    // A new destination always shows the whole dock.
    LaunchedEffect(active) { tucked = false }
    val tuckWatcher = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < -TUCK_THRESHOLD) {
                    tucked = true
                } else if (consumed.y > TUCK_THRESHOLD || available.y > 0f) {
                    // Scrolling back up, or pulling at the top of the list: the stops come back.
                    tucked = false
                }
                return Offset.Zero
            }
        }
    }
    val fan = rememberOrbFanState()
    val modes = orbModes()
    val motion = OsTheme.motion
    val tuck by animateFloatAsState(
        targetValue = if (tucked) 1f else 0f,
        animationSpec = if (motion.animationsEnabled) spring(dampingRatio = 0.8f, stiffness = 420f) else snap(),
        label = "dockTuck",
    )

    Box(Modifier.fillMaxSize()) {
        OpenScannerNavHost(
            backStack = backStack,
            installers = installers,
            modifier = Modifier
                .fillMaxSize()
                // The rail takes the leading edge, so the screens and the list pane start beside it, not under it.
                .then(if (rail) Modifier.padding(start = OsWindowLayout.RailWidth) else Modifier)
                .nestedScroll(tuckWatcher)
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
                    // The board's fade behind the dock: content dissolves into the paper instead of sliding under the
                    // glass edge. It thins as the dock tucks away, so the list reads right down to the orb. A rail has
                    // no
                    // bottom edge to fade into, so it draws none.
                    if (!rail) Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(200.dp)
                            .graphicsLayer { alpha = 1f - 0.45f * tuck }
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.74f to OsTheme.colors.paper,
                                    1f to OsTheme.colors.paper,
                                ),
                            ),
                    )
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
                            // The same tuck as the bottom dock (idea board 11): the stops slide in to the orb while a
                            // list scrolls.
                            tuck = maxOf(tuck, fan.openFraction.coerceIn(0f, 1f)),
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
                            // The bar steps aside while the fan is open, so the lower beads never sit on its stops.
                            tuck = maxOf(tuck, fan.openFraction.coerceIn(0f, 1f)),
                            fan = fan,
                            modes = modes,
                            onPickMode = { mode -> backStack.openCamera(mode.id) },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                // 58dp in from each side and 24dp up, per the board; the dock adds 24dp of its own
                                // round the bar so its shadow has room inside the cut-out layer.
                                .padding(start = 34.dp, end = 34.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The modes the orb fans out: the everyday five, each with its Fold icon. */
@Composable
private fun orbModes(): List<OrbMode> {
    val document = stringResource(R.string.orb_mode_document)
    val receipt = stringResource(R.string.orb_mode_receipt)
    val idCard = stringResource(R.string.orb_mode_idcard)
    val book = stringResource(R.string.orb_mode_book)
    val qr = stringResource(R.string.orb_mode_qr)
    return remember(document, receipt, idCard, book, qr) {
        listOf(
            OrbMode("document", document, OsIcons.Page),
            OrbMode("receipt", receipt, OsIcons.Receipt),
            OrbMode("idcard", idCard, OsIcons.IdCard),
            OrbMode("book", book, OsIcons.Book),
            OrbMode("barcode", qr, OsIcons.Qr),
        )
    }
}

/**
 * The floating dock. Switching to a top-level destination keeps the stack shallow, which is what
 * makes the three slots feel like tabs rather than a growing pile (FR-UX-004).
 *
 * [tuck] runs from 0 (the whole bar) to 1 (only the orb): the bar narrows and fades and its stops slide in under the
 * orb.
 */
@Composable
private fun Dock(
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    glassState: GlassState,
    tuck: Float,
    fan: OrbFanState,
    modes: List<OrbMode>,
    onPickMode: (OrbMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scanModesLabel = stringResource(R.string.cd_scan_orb_modes)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = 1f - 0.62f * tuck
                    alpha = 1f - tuck
                }
                // The board masks a round hole out of the middle of the bar (`circle 48px`, edge at 47px), and the
                // orb sits in it rather than on top of the glass. The layer is 24dp larger than the bar on every
                // side so the bar's shadow is drawn inside it rather than cut off at the bar's edge.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawCircle(color = Color.Black, radius = 47.dp.toPx(), blendMode = BlendMode.Clear)
                }
                .padding(24.dp),
        ) {
            GlassSurface(
                state = glassState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp),
                shape = RoundedCornerShape(OsTheme.shape.dock),
            ) {
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    OsDockSlot(
                        label = stringResource(R.string.nav_library),
                        icon = OsIcons.Library,
                        selected = active == DockDestination.LIBRARY,
                        onClick = { onSelect(DockDestination.LIBRARY) },
                        modifier = Modifier.graphicsLayer { translationX = 40.dp.toPx() * tuck },
                    )
                    OsDockSlot(
                        label = stringResource(R.string.nav_settings),
                        icon = OsIcons.Settings,
                        selected = active == DockDestination.SETTINGS,
                        onClick = { onSelect(DockDestination.SETTINGS) },
                        modifier = Modifier.graphicsLayer { translationX = -40.dp.toPx() * tuck },
                    )
                }
            }
        }
        OrbModeFan(
            modes = modes,
            progress = fan.openFraction,
            hovered = fan.hovered,
            glassState = glassState,
        )
        ScanOrb(
            onClick = { onSelect(DockDestination.SCAN) },
            contentDescription = stringResource(R.string.cd_scan_orb),
            size = 76.dp,
            modifier = Modifier
                .osSharedElement(SharedKeys.SCAN_ORB)
                .orbFan(fan, modes, onPickMode)
                // TalkBack reaches the modes as actions on the orb, since a hold-and-slide is not a gesture it can
                // make.
                .semantics {
                    customActions = modes.map { mode ->
                        CustomAccessibilityAction(scanModesLabel.format(mode.label)) {
                            onPickMode(mode)
                            true
                        }
                    }
                },
        )
    }
}

/**
 * The dock as a vertical glass rail on the leading edge of a medium or expanded window (FR-UX-008). It carries the same
  * two stops and the same orb as the bottom dock: the orb sits in a round cut-out in the middle of the bar, and the
  * stops
 * sit above and below it.
 */
@Composable
private fun DockRail(
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    glassState: GlassState,
    tuck: Float,
    fan: OrbFanState,
    modes: List<OrbMode>,
    onPickMode: (OrbMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scanModesLabel = stringResource(R.string.cd_scan_orb_modes)
    Box(modifier.width(OsWindowLayout.RailWidth), contentAlignment = Alignment.Center) {
        // The bar narrows toward the orb and fades as it tucks, as the bottom dock does. The orb is not in this box.
        Box(
            Modifier.graphicsLayer {
                scaleY = 1f - 0.62f * tuck
                alpha = 1f - tuck
            },
        ) {
            GlassSurface(
                state = glassState,
                modifier = Modifier
                    .width(RAIL_BAR_WIDTH)
                    .height(RAIL_BAR_HEIGHT)
                    // The same cut-out as the bottom dock: the layer is offscreen so the clear is drawn through the
                    // glass.
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawCircle(color = Color.Black, radius = RAIL_CUTOUT_RADIUS.toPx(), blendMode = BlendMode.Clear)
                    },
                shape = RoundedCornerShape(OsTheme.shape.dock),
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(vertical = 14.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // The stops slide in toward the orb as the bar tucks, one from each end (the bottom dock slides its
                    // two).
                    OsDockSlot(
                        label = stringResource(R.string.nav_library),
                        icon = OsIcons.Library,
                        selected = active == DockDestination.LIBRARY,
                        onClick = { onSelect(DockDestination.LIBRARY) },
                        modifier = Modifier.graphicsLayer { translationY = RAIL_TUCK_TRAVEL.toPx() * tuck },
                    )
                    OsDockSlot(
                        label = stringResource(R.string.nav_settings),
                        icon = OsIcons.Settings,
                        selected = active == DockDestination.SETTINGS,
                        onClick = { onSelect(DockDestination.SETTINGS) },
                        modifier = Modifier.graphicsLayer { translationY = -RAIL_TUCK_TRAVEL.toPx() * tuck },
                    )
                }
            }
        }
        OrbModeFan(
            modes = modes,
            progress = fan.openFraction,
            hovered = fan.hovered,
            glassState = glassState,
        )
        ScanOrb(
            onClick = { onSelect(DockDestination.SCAN) },
            contentDescription = stringResource(R.string.cd_scan_orb),
            size = 76.dp,
            modifier = Modifier
                .osSharedElement(SharedKeys.SCAN_ORB)
                .orbFan(fan, modes, onPickMode)
                .semantics {
                    customActions = modes.map { mode ->
                        CustomAccessibilityAction(scanModesLabel.format(mode.label)) {
                            onPickMode(mode)
                            true
                        }
                    }
                },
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

/** How far a list must move in one go before the dock tucks or comes back, in pixels: a nudge does nothing. */
private const val TUCK_THRESHOLD = 6f

/** The dock's own fade as the camera takes over; the orb itself travels as a shared element. */
private const val DOCK_FADE_MILLIS = 260

/** The rail's glass bar: narrower than the rail's column, tall enough for the two stops and the orb's cut-out. */
private val RAIL_BAR_WIDTH = 72.dp
private val RAIL_BAR_HEIGHT = 248.dp

/** The round cut-out the orb sits in, as on the bottom dock. */
private val RAIL_CUTOUT_RADIUS = 47.dp

/** How far each rail stop travels toward the orb when the rail tucks: from its end of the bar to the orb. */
private val RAIL_TUCK_TRAVEL = 84.dp
