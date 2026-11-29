// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.openscanner.core.security.SecretVault

/**
 * "Open in Obsidian": the note a send wrote, opened in the vault it went to (FR-SND-015).
 *
 * The URI is Obsidian's `obsidian://open` form: `vault` is the vault's name, and `file` is the note's path relative to the vault's
 * folder, percent-encoded. A send's result id is that path, so the Sending screen can offer the link after a send with
 * [intent]. An intent is null when Obsidian is not installed or no vault is set up, so nothing is offered that cannot open.
 */
object ObsidianOpen {
    const val PACKAGE = "md.obsidian"

    /** Whether Obsidian is installed on this device. */
    fun installed(context: Context): Boolean = context.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    /** The intent that opens [relativePath] (or just the vault, when it is null) in Obsidian, or null when that is not possible. */
    fun intent(context: Context, vault: SecretVault, relativePath: String?): Intent? {
        val name = vault.read(ObsidianVaultNames.VAULT_NAME)?.takeIf { it.isNotBlank() } ?: return null
        if (!installed(context)) return null
        return Intent(Intent.ACTION_VIEW, ObsidianLinks.openUri(name, relativePath).toUri())
            .setPackage(PACKAGE)
    }
}

/** The `obsidian://open` address, built without a platform type so the form is tested on the host. */
internal object ObsidianLinks {
    fun openUri(vault: String, file: String?): String {
        val query = "vault=" + percentEncode(vault) + (file?.let { "&file=" + percentEncode(it) }.orEmpty())
        return "obsidian://open?$query"
    }

    /** RFC 3986 percent-encoding of UTF-8 bytes: a space is `%20`, never `+`, which an address would read as a plus sign. */
    fun percentEncode(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xff
            val c = code.toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~' || c == '/') {
                out.append(c)
            } else {
                out.append('%').append("%02X".format(code))
            }
        }
        return out.toString()
    }
}
