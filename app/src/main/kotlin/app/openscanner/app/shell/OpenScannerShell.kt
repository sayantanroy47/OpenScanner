package app.openscanner.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.AppGraph
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.OsDockSlot
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.ScanOrb
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.DockDestination
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.activeDockDestination

/**
 * The app shell: the navigation host, the floating dock and the Scan orb (IMPLEMENTATION_PLAN
 * Phase 1).
 *
 * The dock has exactly three slots and the orb sits above them so a one-handed user can reach it
 * (FR-UX-004). The dock is the only glass surface on a browsing screen, well inside the 3–4
 * surface budget in ADR §6.
 */
@Composable
fun OpenScannerShell(
    graph: AppGraph,
    backStack: NavBackStack<NavKey>,
    modifier: Modifier = Modifier,
) {
    val glassState = rememberGlassState()
    val snackbarHostState = remember { SnackbarHostState() }
    val undoHost = rememberUndoHost(snackbarHostState)
    val active = backStack.activeDockDestination()

    // The camera is a full-screen destination: no dock, no glass over the viewfinder.
    val showDock = active != DockDestination.SCAN

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = OsTheme.colors.background,
        contentColor = OsTheme.colors.ink,
        snackbarHost = { OsSnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            OpenScannerNavHost(
                backStack = backStack,
                installers = graph.entryInstallers,
                modifier = Modifier
                    .fillMaxSize()
                    .glassSource(glassState),
            )

            if (showDock) {
                Dock(
                    active = active,
                    onSelect = { destination -> backStack.switchTo(destination) },
                    glassState = glassState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                )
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
    val scanLabel = stringResource(R.string.nav_scan)
    val libraryLabel = stringResource(R.string.nav_library)
    val settingsLabel = stringResource(R.string.nav_settings)

    GlassSurface(
        state = glassState,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OsTheme.shape.dock),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsDockSlot(
                label = libraryLabel,
                selected = active == DockDestination.LIBRARY,
                onClick = { onSelect(DockDestination.LIBRARY) },
                modifier = Modifier.weight(1f),
            )

            // The orb occupies the middle slot and rises above the bar.
            Box(Modifier.width(88.dp), contentAlignment = Alignment.Center) {
                ScanOrb(
                    onClick = { onSelect(DockDestination.SCAN) },
                    contentDescription = stringResource(R.string.cd_scan_orb),
                    label = scanLabel,
                    size = 64.dp,
                )
            }

            OsDockSlot(
                label = settingsLabel,
                selected = active == DockDestination.SETTINGS,
                onClick = { onSelect(DockDestination.SETTINGS) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Top-level destinations keep the stack at `[Library, route]`, so back always returns to the
 * library and never walks through every tab the user visited.
 */
private fun NavBackStack<NavKey>.switchTo(destination: DockDestination) {
    val route = destination.route
    if (lastOrNull() == route) return
    clear()
    add(LibraryRoute)
    if (route != LibraryRoute) add(route)
}

/** The undo host is created here so the shell owns one snackbar queue for the whole app. */
@Composable
internal fun rememberShellUndoHost(state: SnackbarHostState) = rememberUndoHost(state)
