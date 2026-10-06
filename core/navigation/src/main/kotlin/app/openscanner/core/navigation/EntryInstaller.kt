package app.openscanner.core.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import kotlinx.serialization.json.Json

/**
 * The navigation seam (IMPLEMENTATION_PLAN §3.3).
 *
 * Each feature installs its own entries for its own keys; `app` never lists screens. Adding a
 * feature therefore adds no code to the navigation host.
 */
fun interface EntryInstaller {
    fun EntryProviderScope<NavKey>.install()
}

/**
 * The navigation host. It builds one `EntryProvider` from every registered [EntryInstaller] and
 * renders the current back stack (ARD §6: single activity, Navigation 3, saveable back stack).
 */
@Composable
fun OpenScannerNavHost(
    backStack: SnapshotStateList<NavKey>,
    installers: List<EntryInstaller>,
    modifier: kotlin.Modifier = kotlin.Modifier,
) {
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        entryProvider = entryProvider {
            installers.forEach { installer -> installer.install() }
        },
    )
}

/** Creates the saveable back stack used by the single activity. */
@Composable
fun rememberAppBackStack(start: NavKey): SnapshotStateList<NavKey> = rememberNavBackStack(start)

/**
 * A JSON-serialisable back stack, kept for the tests and for restoring a specific stack (the Scan
 * orb and the launcher shortcut start with `[Camera]`, ARD §6).
 */
fun backStackOf(vararg keys: NavKey): SnapshotStateList<NavKey> = keys.toList().toMutableStateList()

private val json = Json { classDiscriminator = "route" }

/** Saves and restores a back stack across process death without relying on NavDisplay internals. */
val NavBackStackSaver: Saver<SnapshotStateList<NavKey>, String> = Saver(
    save = { stack -> json.encodeToString(stack.toList()) },
    restore = { text ->
        runCatching {
            json.decodeFromString<List<NavKey>>(text).toMutableStateList()
        }.getOrNull()
    },
)

/** Helper for tests: remember a stack that survives configuration changes. */
@Composable
fun rememberSavedBackStack(start: NavKey): SnapshotStateList<NavKey> =
    rememberSaveable(saver = NavBackStackSaver) { backStackOf(start) }
