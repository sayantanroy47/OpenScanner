// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppContainer
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.R
import app.openscanner.app.ScanShortcuts
import app.openscanner.core.designsystem.component.OsDockSlot
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.DockDestination
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.activeDockDestination
import app.openscanner.core.ui.LocalScanIconControl
import app.openscanner.core.ui.LocalSnackbarHostState
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.core.ui.ScanIconControl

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
    val active = backStack.activeDockDestination()

    // The navigator is app-scoped and the back stack belongs to the composition; binding them here
    // is what lets a feature navigate without holding a reference to either.
    LaunchedEffect(backStack) { container.navigator.attach(backStack) }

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

    // **The ViewModel factory, provided once for the whole app (1.1-19 step 5).** A screen cannot reach
    // the graph itself — `core:ui` may not depend on `app`, which owns it — so this is the seam: the
    // screens read `LocalViewModelFactory` and get the graph's factory without knowing where it came from.
    //
    // Taken from `application.graph`, the same instance the installers above use, for the reason the
    // one-graph Konsist rule exists: a second factory over a second graph would hand two screens two
    // different singletons, and every `@SingleIn(AppScope::class)` binding would exist twice.
    LocalViewModelFactoryProvider(factory = application.graph.metroViewModelFactory) {
        CompositionLocalProvider(
            LocalUndoHost provides undoHost,
            LocalSnackbarHostState provides snackbarHostState,
            LocalScanIconControl provides scanIcon,
        ) {
            Scaffold(
                modifier = modifier.fillMaxSize(),
                containerColor = OsTheme.colors.background,
                contentColor = OsTheme.colors.ink,
                // Above the dock where there is one, so an undo is never drawn over the orb and the tabs.
                snackbarHost = {
                    OsSnackbarHost(
                        snackbarHostState,
                        modifier = if (dockVisible) Modifier.padding(bottom = DOCK_CLEARANCE) else Modifier,
                    )
                },
                // Edge to edge: every screen draws behind the system bars and pads its own controls clear of them.
                // The scaffold's default insets lifted every screen above the navigation bar and left a strip of bare
                // paper under the camera's sheet and the dock's fade.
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
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(bottom = padding.calculateBottomPadding()),
                    ) {
                        OpenScannerNavHost(
                            backStack = backStack,
                            installers = installers,
                            modifier = Modifier
                                .fillMaxSize()
                                .glassSource(glassState),
                        )

                        if (dockVisible) {
                            // The board's fade behind the dock: content dissolves into the paper instead of
                            // sliding under the glass edge.
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            0.74f to OsTheme.colors.paper,
                                            1f to OsTheme.colors.paper,
                                        ),
                                    ),
                            )
                            Dock(
                                active = active,
                                onSelect = { destination -> backStack.switchTo(destination) },
                                glassState = glassState,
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
}

/**
 * The floating dock. Switching to a top-level destination keeps the stack shallow, which is what
 * makes the three slots feel like tabs rather than a growing pile (FR-UX-004).
 */
@Composable
private fun Dock(
    active: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    glassState: GlassState,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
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
                    )
                    OsDockSlot(
                        label = stringResource(R.string.nav_settings),
                        icon = OsIcons.Settings,
                        selected = active == DockDestination.SETTINGS,
                        onClick = { onSelect(DockDestination.SETTINGS) },
                    )
                }
            }
        }
        ScanOrb(
            onClick = { onSelect(DockDestination.SCAN) },
            contentDescription = stringResource(R.string.cd_scan_orb),
            size = 76.dp,
        )
    }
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
