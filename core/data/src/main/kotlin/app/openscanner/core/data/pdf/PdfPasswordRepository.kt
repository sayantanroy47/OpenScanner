// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.core.security.secrets.SecretTamperedException
import java.io.IOException

/**
 * The password a person chose to remember for a protected PDF (M3 3.2, FR-VWR-007).
 *
 * The password is never in the database: it is a secret in the app's [SecretStore], sealed under the Keystore-wrapped key, and
 * its name is built from the document or the address it belongs to. A secret that no longer authenticates is treated as never
 * having been remembered, and removed, so the person is asked again rather than shown a stale or substituted value.
 */
class PdfPasswordRepository(
    private val secrets: SecretStore,
) {
    /** The password remembered for [key], or null when there is none or it cannot be read. */
    suspend fun remembered(key: String): String? = try {
        secrets.get(nameOf(key))?.decodeToString()
    } catch (tampered: SecretTamperedException) {
        secrets.remove(nameOf(key))
        null
    } catch (unreadable: IOException) {
        null
    }

    /** Remembers [password] for [key], replacing any earlier one. An empty password is not remembered. */
    suspend fun remember(key: String, password: String) {
        if (password.isEmpty()) return
        secrets.put(nameOf(key), password.encodeToByteArray())
    }

    /** Forgets the password for [key]; nothing is remembered for it afterwards. */
    suspend fun forget(key: String) {
        secrets.remove(nameOf(key))
    }

    companion object {
        /** The key of a document in the library. */
        fun documentKey(id: DocumentId): String = "document:${id.value}"

        /** The key of a PDF opened from outside the library, by its address. */
        fun externalKey(uri: String): String = "uri:$uri"

        private fun nameOf(key: String): String = "pdf-password:$key"
    }
}
