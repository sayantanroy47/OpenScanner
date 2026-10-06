package app.openscanner.feature.library.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject

/**
 * The library's navigation entries (IMPLEMENTATION_PLAN §3.3).
 *
 * This is the whole of the library's contribution to navigation: adding this module to the build
 * makes the screen reachable, and no other module changes.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class LibraryEntries : EntryInstaller {
    override val order: Int = 100

    override fun EntryProviderScope<NavKey>.install() {
        entry<LibraryRoute> {
            LibraryScreen(onSearch = { /* the search screen contributes its own entry (Phase 10) */ })
        }
    }
}

/** A destination whose feature has not landed yet; every phase replaces one of these. */
@Composable
internal fun PendingFeatureScreen(id: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = id,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
