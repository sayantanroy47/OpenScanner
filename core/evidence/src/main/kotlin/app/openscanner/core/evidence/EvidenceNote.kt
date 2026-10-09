// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What is known while the scan is being taken and is wanted when it is sealed (M1 1.23-02): where the phone was, if the person
 * allowed it, and whether the pages carry a visible stamp. Kept beside the document until the seal reads it.
 */
@Serializable
data class EvidenceNote(
    val location: EvidenceManifest.LocationInfo? = null,
    val stamp: Boolean = false,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun encode(note: EvidenceNote): String = json.encodeToString(serializer(), note)

        fun decode(text: String): EvidenceNote? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}
