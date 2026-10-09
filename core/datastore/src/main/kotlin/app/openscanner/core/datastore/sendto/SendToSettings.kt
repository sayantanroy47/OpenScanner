// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.sendto

import kotlinx.serialization.Serializable

/**
 * Where saved exports go and what they are called (M1 1.11-10, FR-SND-002).
 *
 * The folder is a Storage Access Framework **tree URI** the person picked once; the app holds a persisted read/write grant
 * on it, so saving is one tap after the first time and needs no storage permission. It is stored as the string the picker
 * returned, and an unreadable or revoked one is simply asked for again.
 */
@Serializable
data class SendToSettings(
    /** The folder saves go into, or null until the person has chosen one. */
    val defaultFolderUri: String? = null,
    /**
     * The filename template (`{title}`, `{date}`, ...), or null for the app's default. Kept as text because the template
     * language belongs to `core:domain`, which this module does not depend on.
     */
    val filenameTemplate: String? = null,
) {
    companion object {
        val Default = SendToSettings()
    }
}
