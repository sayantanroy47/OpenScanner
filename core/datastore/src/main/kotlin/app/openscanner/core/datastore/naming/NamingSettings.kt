// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.naming

import kotlinx.serialization.Serializable

/**
 * How documents are named when they are saved (M1 2.3-01, FR-AI-003).
 *
 * The template is kept as text because its language belongs to `core:domain`, which this module does not depend on. A null
 * template means the app's default, so a fresh install and an install that never opened the editor behave the same.
 */
@Serializable
data class NamingSettings(
    /** False turns automatic naming off: documents keep the titles they were given. */
    val enabled: Boolean = true,
    /** The naming template, or null for the app's default. */
    val template: String? = null,
) {
    companion object {
        val Default = NamingSettings()
    }
}
