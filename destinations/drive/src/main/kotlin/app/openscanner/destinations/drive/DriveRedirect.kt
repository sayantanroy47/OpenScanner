// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.SecretVault

/**
 * What the consent page's redirect carries, recorded for [DriveAuth.finishConnect] (FR-SND-006).
 *
 * Kept apart from the Activity so it can be tested without one. It reads the query, writes it to the vault and nothing
 * else: no request is made from a redirect, which any app or web page can fire at this scheme.
 */
internal object DriveRedirect {
    /**
     * Records the `code` and `state` of [redirectUri], or its `error`. Returns whether anything was recorded.
     *
     * A redirect that arrives when no sign-in was started is ignored: there is no verifier it could be exchanged with,
     * and keeping it would only give a later sign-in something stale to trip over.
     */
    fun record(redirectUri: String, vault: SecretVault): Boolean {
        val pendingState = vault.read(DriveVaultNames.PENDING_STATE) ?: return false
        val query = UrlCodec.queryOf(redirectUri)
        val error = query["error"]
        val code = query["code"]
        val state = query["state"]
        // Any installed app can fire this scheme at the activity. Only a redirect that carries the state this app sent is the browser's
        // answer, so a stray one cannot abort the sign-in or replace its code.
        if (state == null ||
            !java.security.MessageDigest.isEqual(state.toByteArray(Charsets.UTF_8), pendingState.toByteArray(Charsets.UTF_8))
        ) {
            return false
        }
        return when {
            error != null -> {
                vault.write(DriveVaultNames.PENDING_ERROR, error)
                true
            }

            !code.isNullOrEmpty() && !state.isNullOrEmpty() -> {
                vault.write(DriveVaultNames.PENDING_CODE, code)
                vault.write(DriveVaultNames.PENDING_RETURNED_STATE, state)
                true
            }

            else -> {
                false
            }
        }
    }
}
