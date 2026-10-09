// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.onboarding

import kotlinx.serialization.Serializable

/**
 * Whether the person has been through the first-run screens (M1 1.25-01, FR-UX-012).
 *
 * One flag, written when they finish or skip, so the screens are shown once and never again - not on an update, not after
 * clearing the library, only after the app's own data is cleared.
 */
@Serializable
data class OnboardingSettings(
    val done: Boolean = false,
) {
    companion object {
        val Default = OnboardingSettings()

        /** The settings store the flag is kept in; the first-run screens write it and the shell reads it. */
        const val STORE = "onboarding"
    }
}
