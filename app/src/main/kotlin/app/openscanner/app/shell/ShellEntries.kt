// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.R
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.DesignGalleryRoute
import app.openscanner.core.navigation.DiagnosticsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LicensesRoute

/**
 * The shell's own destinations: the debug design gallery, the licences screen and the diagnostics
 * screen.
 *
 * Only destinations that have no feature of their own live here. The camera's placeholder used to be
 * registered here too, on the assumption that a later registration replaces an earlier one - it does not:
 * `addEntryProvider` throws `An entry with the same clazz has already been added`, which is what it did
 * once `CameraEntries` landed in Phase 3. A placeholder must be *removed*, not shadowed.
 *
 * **The trash moved out in 1.1-16**, to `LibraryEntries` alongside the screen that answers it. Licences
 * and diagnostics are still placeholders: their strings live here until the licences screen is built in
 * `feature/settings/impl` and the diagnostics route is removed.
 */
object ShellEntries : EntryInstaller {
    override val order: Int = 10_000

    override fun EntryProviderScope<NavKey>.install() {
        entry<DesignGalleryRoute> {
            DesignGalleryScreen()
        }
        entry<LicensesRoute> {
            PendingScreen(
                title = stringResource(R.string.shell_licenses_title),
                message = stringResource(R.string.shell_licenses_intro),
            )
        }
        entry<DiagnosticsRoute> {
            PendingScreen(
                title = stringResource(R.string.shell_diagnostics_title),
                message = stringResource(R.string.shell_diagnostics_intro),
            )
        }
    }
}

/** A calm placeholder for a destination whose feature has not landed yet. */
@Composable
internal fun PendingScreen(title: String, message: String) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = title, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
        Text(
            text = message,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
