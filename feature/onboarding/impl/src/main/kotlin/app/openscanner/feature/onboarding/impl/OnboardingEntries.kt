// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OnboardingRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The first-run destination (ADR-0014): shown once, and left either into the camera for a first scan or into the library.
 * Either way the library is under it, so Back from the camera is the library and not the screens again.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class OnboardingEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 5

        override fun EntryProviderScope<NavKey>.install() {
            entry<OnboardingRoute> {
                OnboardingScreen(
                    onFinished = { scan ->
                        if (scan) {
                            navigator.replaceAll(LibraryRoute, CameraRoute())
                        } else {
                            navigator.replaceAll(LibraryRoute)
                        }
                    },
                )
            }
        }
    }
