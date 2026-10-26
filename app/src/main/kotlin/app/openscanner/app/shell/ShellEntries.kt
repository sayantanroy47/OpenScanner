// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.app.BuildConfig
import app.openscanner.core.navigation.DesignGalleryRoute
import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/**
 * The shell's own destination: the debug design gallery.
 *
 * Only destinations that have no feature of their own live here. The camera's placeholder used to be
 * registered here, on the assumption that a later registration replaces an earlier one - it does not:
 * `addEntryProvider` throws `An entry with the same clazz has already been added`, which is what it did
 * once `CameraEntries` landed in Phase 3. A placeholder must be *removed*, not shadowed.
 *
 * **1.1-16 emptied this of placeholders.** The trash moved to `LibraryEntries` and the licences screen to
 * `SettingsEntries`, each beside the screen that answers its route, and `DiagnosticsRoute` and
 * `PendingScreen` were deleted. `PendingScreen` in particular is a thing this project should not be able to
 * reach for again: it made "a destination exists but shows nothing" look like progress, and the phase's own
 * exit check greps for its absence.
 *
 * The design gallery stays because it genuinely has no feature: it is a debug view of
 * `core:designsystem`, which owns no navigation of its own.
 *
 * ## The first contribution point on Metro (1.1-19)
 *
 * This is the pilot for [`ContributesIntoSet`], chosen because it is the **only** `EntryInstaller` with no
 * dependencies: an `object` whose `install()` touches nothing. Every other one takes an `AppNavigator` plus
 * a repository, an actions object or a registry, so contributing them means those bindings exist in
 * `AppGraph` first and Metro is applied to the feature module that owns them. This one proves the mechanism
 * — that a contributed installer reaches `appContainerEntryInstallers` without that file naming it — without
 * that pre-work.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ShellEntries : EntryInstaller {
    override val order: Int = 10_000

    override fun EntryProviderScope<NavKey>.install() {
        // The gallery is a developer's view of the design system. Nothing opens it, and most of its controls are placeholders, so a
        // release build does not carry it.
        if (BuildConfig.DEBUG) {
            entry<DesignGalleryRoute> {
                DesignGalleryScreen()
            }
        }
    }
}
