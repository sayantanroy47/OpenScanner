// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.convert

import kotlinx.serialization.Serializable

/** The conversion tools' remembered choices (C4). */
@Serializable
data class ConvertSettings(
    /**
     * Whether PDF to document shows the recognised text of scanned pages to check before the document is written (G-005). On by
     * default: a misread word in a contract is worth a look. "Do not check scanned text again" turns it off, and the tool's own
     * switch turns it back on.
     */
    val checkScannedText: Boolean = true,
) {
    companion object {
        /** The settings store these are kept in. */
        const val STORE = "convert"

        val Default = ConvertSettings()
    }
}
