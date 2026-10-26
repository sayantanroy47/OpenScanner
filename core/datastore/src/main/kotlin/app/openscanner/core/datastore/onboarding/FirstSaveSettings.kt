// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.onboarding

import kotlinx.serialization.Serializable

/**
 * The privacy promise that waits for the first saved page (Milestone R, R.12, the O2 call).
 *
 * The first-run camera sets [promiseDue] when the first run opens. The Review reads it when the page is saved, shows the
 * one-time glass note "Saved on this phone. No account, nothing uploaded." and clears it on Keep it or Scan another page.
 * Kept beside the first-run flag rather than in the Review, so the Review needs no camera code to know whether to say it.
 */
@Serializable
data class FirstSaveSettings(
    val promiseDue: Boolean = false,
) {
    companion object {
        /** The settings store the promise is kept in. */
        const val STORE = "first_save"

        val Default = FirstSaveSettings()
    }
}
