// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.core.security.SecretVault
import app.openscanner.destinations.dropbox.DropboxJson.long
import app.openscanner.destinations.dropbox.DropboxJson.string
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom

/** An access token for one request, or why there is none and what the upload should report instead. */
internal sealed interface AccessToken {
    data class Granted(val value: String) : AccessToken

    data class Refused(val result: UploadResult) : AccessToken
}

/** Where [DropboxClient] gets its access token. [forceRefresh] is set after a 401, when the cached token was rejected. */
internal interface AccessTokenSource {
    /**
     * [forceRefresh] is set after a 401, and [rejected] is the token that was refused. A forced refresh is for that token only: when another
     * request has already replaced it, the new token is returned, so two requests refused together cost one refresh.
     */
    suspend fun accessToken(forceRefresh: Boolean, rejected: String? = null): AccessToken
}

/**
 * Signing in to Dropbox with the authorization-code flow and PKCE, through the person's browser (FR-SND-009).
 *
 * The flow is the same as Drive's (phase 2.4, spike S6), with Dropbox's parameters: there is no client secret, the authorization
 * asks for an offline grant (`token_access_type=offline`) so the code exchange returns a refresh token, and the redirect is
 * `db-<app key>://auth`.
 *
 * 1. [authorizationUrl] makes a [PkceChallenge] and a random `state`, keeps both in the [SecretVault], and returns the consent page;
 * 2. `DropboxRedirectActivity` records the `code` and `state` Dropbox sends back, without touching the network;
 * 3. [finishConnect] checks the state, exchanges the code with the verifier, and keeps the refresh token in the vault.
 *
 * Dropbox does not rotate the refresh token on a refresh, so a refresh only replaces the access token, which lives in memory with its
 * expiry. Every request goes through [EgressHttp] as [EgressPurpose.DESTINATION_AUTH].
 */
internal class DropboxAuth(
    private val settings: DropboxSettings,
    private val vault: SecretVault,
    private val http: EgressHttp,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) : AccessTokenSource {
    private val mutex = Mutex()

    @Volatile
    private var cached: CachedToken? = null

    private class CachedToken(val value: String, val expiresAtMillis: Long)

    /**
     * Starts a sign-in: a fresh verifier and state replace any earlier unfinished one, and anything a previous redirect left behind is
     * discarded, so a stale code can never be exchanged with the new verifier.
     */
    fun authorizationUrl(): String {
        val pkce = PkceChallenge.generate(random)
        val state = PkceChallenge.randomToken(random)
        clearPending()
        vault.write(DropboxVaultNames.PENDING_VERIFIER, pkce.verifier)
        vault.write(DropboxVaultNames.PENDING_STATE, state)
        return UrlCodec.url(
            settings.authorizationEndpoint,
            listOf(
                "client_id" to settings.appKey,
                "redirect_uri" to settings.redirectUri,
                "response_type" to "code",
                "token_access_type" to "offline",
                "code_challenge" to pkce.challenge,
                "code_challenge_method" to pkce.method,
                "state" to state,
            ),
        )
    }

    /**
     * Finishes the sign-in the browser returned from. Returns true when a refresh token was stored.
     *
     * Returns false and leaves the pending sign-in alone while the browser has not come back yet. Otherwise the pending values are
     * deleted before anything else happens, whatever the outcome: an authorization code is single-use.
     */
    suspend fun finishConnect(): Boolean = mutex.withLock {
        val verifier = vault.read(DropboxVaultNames.PENDING_VERIFIER)
        val expectedState = vault.read(DropboxVaultNames.PENDING_STATE)
        val code = vault.read(DropboxVaultNames.PENDING_CODE)
        val returnedState = vault.read(DropboxVaultNames.PENDING_RETURNED_STATE)
        val error = vault.read(DropboxVaultNames.PENDING_ERROR)

        if (verifier == null || expectedState == null) {
            clearPending()
            return@withLock false
        }
        if (code == null && error == null) return@withLock false
        clearPending()
        if (error != null || code == null || returnedState == null || !sameState(expectedState, returnedState)) {
            return@withLock false
        }

        val reply = postForm(
            settings.tokenEndpoint,
            listOf(
                "code" to code,
                "grant_type" to "authorization_code",
                "code_verifier" to verifier,
                "client_id" to settings.appKey,
                "redirect_uri" to settings.redirectUri,
            ),
        )
        val sent = (reply as? EgressResult.Sent)?.value ?: return@withLock false
        if (!sent.isSuccess) return@withLock false
        val json = DropboxJson.objectOf(sent)
        val refreshToken = json.string("refresh_token") ?: return@withLock false

        vault.write(DropboxVaultNames.REFRESH_TOKEN, refreshToken)
        vault.delete(DropboxVaultNames.SIGN_IN_AGAIN)
        json.string("access_token")?.let { cache(it, json.long("expires_in")) }
        true
    }

    /** Keeps the account's display name, read once after the sign-in, so the Sending list can show it without a request. */
    fun rememberAccount(name: String) {
        vault.write(DropboxVaultNames.ACCOUNT, name)
    }

    /** What is connected, from what the vault holds. No request is made. */
    fun connection(): DestinationConnection = when {
        vault.read(DropboxVaultNames.REFRESH_TOKEN) != null -> {
            DestinationConnection.Connected(account = vault.read(DropboxVaultNames.ACCOUNT))
        }

        vault.read(DropboxVaultNames.SIGN_IN_AGAIN) != null -> {
            DestinationConnection.SignInAgain
        }

        else -> {
            DestinationConnection.NotConnected
        }
    }

    /**
     * Forgets the sign-in: the stored tokens are deleted, so nothing more can be sent. Dropbox keeps the grant on its side until the
     * person removes the app there, which the phase document says.
     */
    suspend fun disconnect() {
        // The access token is taken first, while it can still be refreshed, because the grant is revoked with it below.
        val access = (accessToken(forceRefresh = false) as? AccessToken.Granted)?.value
        mutex.withLock {
            clearPending()
            vault.delete(DropboxVaultNames.REFRESH_TOKEN)
            vault.delete(DropboxVaultNames.SIGN_IN_AGAIN)
            vault.delete(DropboxVaultNames.ACCOUNT)
            cached = null
        }
        // Dropbox is asked to revoke the grant after the stored sign-in is gone, so nothing more is sent even if the revoke never arrives.
        // Its outcome changes nothing here, as Drive's revoke does not.
        if (access != null) {
            http.send(
                EgressPurpose.DESTINATION_AUTH,
                HttpCall(
                    method = "POST",
                    url = "${settings.rpcBase}/auth/token/revoke",
                    headers = mapOf("Authorization" to "Bearer $access"),
                ),
            )
        }
    }

    override suspend fun accessToken(forceRefresh: Boolean, rejected: String?): AccessToken = mutex.withLock {
        val current = cached
        val rejectedIsCurrent = rejected == null || current?.value == rejected
        if (current != null && current.expiresAtMillis > now() && (!forceRefresh || !rejectedIsCurrent)) {
            return@withLock AccessToken.Granted(current.value)
        }
        cached = null
        val refreshToken = vault.read(DropboxVaultNames.REFRESH_TOKEN)
            ?: return@withLock AccessToken.Refused(UploadResult.NeedsSignIn)

        val result = postForm(
            settings.tokenEndpoint,
            listOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "client_id" to settings.appKey,
            ),
        )
        when (result) {
            is EgressResult.Blocked -> AccessToken.Refused(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
            is EgressResult.Failed -> AccessToken.Refused(UploadResult.Retry(DropboxReasons.NETWORK))
            is EgressResult.Sent -> refreshed(result.value)
        }
    }

    private fun refreshed(reply: HttpReply): AccessToken {
        val json = DropboxJson.objectOf(reply)
        if (reply.isSuccess) {
            val token = json.string("access_token")
                ?: return AccessToken.Refused(UploadResult.Retry(DropboxReasons.BAD_REPLY))
            cache(token, json.long("expires_in"))
            return AccessToken.Granted(token)
        }
        return when {
            reply.code == HTTP_BAD_REQUEST || reply.code == HTTP_UNAUTHORIZED -> {
                when (json.string("error")) {
                    // The person revoked the app or the grant expired: only a new sign-in helps.
                    "invalid_grant" -> {
                        vault.delete(DropboxVaultNames.REFRESH_TOKEN)
                        vault.write(DropboxVaultNames.SIGN_IN_AGAIN, "1")
                        AccessToken.Refused(UploadResult.NeedsSignIn)
                    }

                    "invalid_client", "unauthorized_client" -> {
                        AccessToken.Refused(UploadResult.Failed(DropboxReasons.CLIENT_REFUSED))
                    }

                    else -> {
                        AccessToken.Refused(UploadResult.Failed(DropboxReasons.REFUSED))
                    }
                }
            }

            reply.code == HTTP_TOO_MANY_REQUESTS -> {
                AccessToken.Refused(UploadResult.Retry(DropboxReasons.RATE_LIMITED, DropboxJson.retryAfterMillis(reply)))
            }

            reply.code >= HTTP_SERVER_ERROR -> {
                AccessToken.Refused(UploadResult.Retry(DropboxReasons.UNAVAILABLE, DropboxJson.retryAfterMillis(reply)))
            }

            else -> {
                AccessToken.Refused(UploadResult.Failed(DropboxReasons.REFUSED))
            }
        }
    }

    /** Keeps [token] until a minute before Dropbox says it expires, so a request never starts with a token about to lapse. */
    private fun cache(token: String, expiresInSeconds: Long?) {
        val lifetime = (expiresInSeconds ?: DEFAULT_LIFETIME_SECONDS) * MILLIS_PER_SECOND
        cached = CachedToken(token, now() + lifetime - EXPIRY_MARGIN_MILLIS)
    }

    private suspend fun postForm(url: String, parameters: List<Pair<String, String>>): EgressResult<HttpReply> {
        val body = UrlCodec.form(parameters).toByteArray(Charsets.UTF_8)
        return http.send(
            EgressPurpose.DESTINATION_AUTH,
            HttpCall(
                method = "POST",
                url = url,
                headers = mapOf("Accept" to "application/json"),
                body = HttpBody.bytes(FORM_TYPE, body),
                // Asking for a token twice is harmless, and the 400's error body says whether the sign-in or the app key is wrong.
                repeatable = true,
            ),
        )
    }

    private fun clearPending() = DropboxVaultNames.PENDING.forEach(vault::delete)

    /** Compared in constant time, so the comparison does not tell an attacker how much of a guessed state was right. */
    private fun sameState(expected: String, returned: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), returned.toByteArray(Charsets.UTF_8))

    private companion object {
        const val FORM_TYPE = "application/x-www-form-urlencoded"
        const val DEFAULT_LIFETIME_SECONDS = 14_400L
        const val MILLIS_PER_SECOND = 1_000L
        const val EXPIRY_MARGIN_MILLIS = 60_000L
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500
    }
}
