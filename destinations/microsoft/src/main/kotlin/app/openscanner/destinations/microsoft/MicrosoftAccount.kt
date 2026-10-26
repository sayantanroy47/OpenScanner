// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.DestinationConnection

/**
 * One Microsoft sign-in with everything that runs on it: the tokens, the Graph calls, the file upload, the OneNote
 * upload, the pickers'
 * listings and the choices the person made.
 *
 * OneDrive, SharePoint and OneNote each hold one of these, with their own [MicrosoftSignIn], so their tokens never
 * meet. The three
 * destinations and the two pickers all reach their collaborators through it.
 */
internal class MicrosoftAccount(
    val sign: MicrosoftSignIn,
    settings: MicrosoftSettings,
    private val vault: SecretVault,
    http: EgressHttp,
) {
    val auth = MicrosoftAuth(sign, settings, vault, http)

    val graph = MicrosoftGraph(http, auth, settings.graphBase)

    val files = MicrosoftFiles(graph, trustedSessionPrefixes = settings.trustedSessionPrefixes)

    val choices = MicrosoftChoices(vault)

    val oneNote = MicrosoftOneNote(graph, choices)

    val browser = MicrosoftBrowser(graph)

    /**
     * When the last `GET /me` for the account name failed. Until [LOOKUP_RETRY_MILLIS] has passed the lookup is not made again, so a send
     * that checks its connection does not wait on Graph for every file while the name keeps failing to arrive.
     */
    @Volatile
    private var nameLookupFailedAt: Long? = null

    /**
     * What is connected. When the sign-in works but its account name is not kept yet, `GET /me` is asked once and the
     * answer kept, so
     * Settings can name the account. A failed lookup leaves the name out rather than failing the connection, and is not asked
     * again for [LOOKUP_RETRY_MILLIS].
     */
    suspend fun connection(): DestinationConnection {
        val state = auth.state()
        if (state !is DestinationConnection.Connected || state.account != null) return state
        val failedAt = nameLookupFailedAt
        if (failedAt != null && System.currentTimeMillis() - failedAt < LOOKUP_RETRY_MILLIS) return state
        val name = graph.accountName()
        return if (name != null) {
            nameLookupFailedAt = null
            auth.rememberAccount(name)
            DestinationConnection.Connected(account = name)
        } else {
            nameLookupFailedAt = System.currentTimeMillis()
            auth.state()
        }
    }

    private companion object {
        /** How long a failed account-name lookup is left alone before it is tried again: ten minutes. */
        const val LOOKUP_RETRY_MILLIS = 10 * 60 * 1000L
    }
}
