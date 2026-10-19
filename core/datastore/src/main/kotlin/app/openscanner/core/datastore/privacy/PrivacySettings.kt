// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.privacy

import kotlinx.serialization.Serializable

/**
 * What the person has allowed the app to send (NFR-PRIV-001, M1 1.9-02).
 *
 * Consent lives in a DataStore of its own so it survives the process: a switch that reset itself at every launch would be a
 * switch nobody could rely on, in either direction. The stored value is the **name** of `EgressConsent`, a string, because
 * `core:datastore` does not depend on the security module that defines it; an unknown or missing name reads as `None`, the
 * refusing default.
 */
@Serializable
data class PrivacySettings(
    /** `EgressConsent.name`; `None` until the person turns downloads on. */
    val consent: String = "None",
    /** Whether a language pack may be downloaded over a metered connection. Off by default: models are megabytes. */
    val downloadOnMobileData: Boolean = false,
) {
    companion object {
        val Default = PrivacySettings()
    }
}
