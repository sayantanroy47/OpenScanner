// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.SecretVault

/**
 * What the sign-in page's redirect carries, recorded for the sign-in in progress (FR-SND-009).
 *
 * Kept apart from the Activity so it can be tested without one. It reads the query, writes it to the vault and nothing
 * else: no request
 * is made from a redirect, which any app or web page can fire at this scheme.
 */
internal object MicrosoftRedirect {
    /**
     * Records the `code` and `state` of [redirectUri], or its `error`. Returns whether anything was recorded.
     *
     * A redirect that arrives when no sign-in was started is ignored: there is no verifier it could be exchanged with.
     */
    fun record(redirectUri: String, vault: SecretVault): Boolean {
        if (vault.read(MicrosoftVaultNames.PENDING_STATE) == null) return false
        val query = UrlCodec.queryOf(redirectUri)
        val error = query["error"]
        val code = query["code"]
        val state = query["state"]
        return when {
            error != null -> {
                vault.write(MicrosoftVaultNames.PENDING_ERROR, error)
                true
            }

            !code.isNullOrEmpty() && !state.isNullOrEmpty() -> {
                vault.write(MicrosoftVaultNames.PENDING_CODE, code)
                vault.write(MicrosoftVaultNames.PENDING_RETURNED_STATE, state)
                true
            }

            else -> false
        }
    }
}
