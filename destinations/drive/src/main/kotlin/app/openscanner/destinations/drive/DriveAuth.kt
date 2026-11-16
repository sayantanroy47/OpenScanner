// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.core.security.SecretVault
import app.openscanner.destinations.drive.DriveJson.long
import app.openscanner.destinations.drive.DriveJson.string
import app.openscanner.feature.sendto.api.DestinationConnection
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

/**
 * Where [DriveClient] gets its access token. [forceRefresh] is set after a 401, and [rejected] is the token that was refused, so a
 * request that was refused with a token another request has already replaced is given the new one rather than a second refresh.
 */
internal interface AccessTokenSource {
    suspend fun accessToken(forceRefresh: Boolean, rejected: String? = null): AccessToken
}

/**
 * Signing in to Google with the authorization-code flow and PKCE, through the person's browser (FR-SND-006).
 *
 * The same code runs in both flavours: there is no Play services sign-in and no AppAuth. The flow is
 * 1. [authorizationUrl] makes a [PkceChallenge] and a random `state`, keeps both in the [SecretVault], and returns the
 *    consent page's address for the browser;
 * 2. `DriveRedirectActivity` records the `code` and `state` Google sends back, without touching the network;
 * 3. [finishConnect] checks the state, exchanges the code with the verifier, and keeps the refresh token in the vault.
 *
 * The access token lives only in memory, with its expiry, and is refreshed from the stored refresh token when it runs
 * out. Every request goes through [EgressHttp] as [EgressPurpose.DESTINATION_AUTH], so each one is in the egress
 * ledger.
 */
internal class DriveAuth(
    private val settings: DriveSettings,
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
     * Starts a sign-in: a fresh verifier and state replace any earlier unfinished one, and anything a previous redirect
     * left behind is discarded, so a stale code can never be exchanged with the new verifier.
     */
    fun authorizationUrl(): String {
        val pkce = PkceChallenge.generate(random)
        val state = PkceChallenge.randomToken(random)
        clearPending()
        vault.write(DriveVaultNames.PENDING_VERIFIER, pkce.verifier)
        vault.write(DriveVaultNames.PENDING_STATE, state)
        return UrlCodec.url(
            settings.authorizationEndpoint,
            listOf(
                "client_id" to settings.clientId,
                "redirect_uri" to settings.redirectUri,
                "response_type" to "code",
                "scope" to DriveSettings.SCOPE,
                "access_type" to "offline",
                "prompt" to "consent",
                "code_challenge" to pkce.challenge,
                "code_challenge_method" to pkce.method,
                "state" to state,
            ),
        )
    }

    /**
     * Finishes the sign-in the browser returned from. Returns true when a refresh token was stored.
     *
     * Returns false and leaves the pending sign-in alone while the browser has not come back yet. Otherwise the pending
     * values are deleted before anything else happens, whatever the outcome: an authorization code is single-use, and a
     * state that did not match means the redirect was not the one this app asked for.
     */
    suspend fun finishConnect(): Boolean = mutex.withLock {
        val verifier = vault.read(DriveVaultNames.PENDING_VERIFIER)
        val expectedState = vault.read(DriveVaultNames.PENDING_STATE)
        val code = vault.read(DriveVaultNames.PENDING_CODE)
        val returnedState = vault.read(DriveVaultNames.PENDING_RETURNED_STATE)
        val error = vault.read(DriveVaultNames.PENDING_ERROR)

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
                "client_id" to settings.clientId,
                "redirect_uri" to settings.redirectUri,
                "grant_type" to "authorization_code",
                "code_verifier" to verifier,
            ),
        )
        val sent = (reply as? EgressResult.Sent)?.value ?: return@withLock false
        if (!sent.isSuccess) return@withLock false
        val json = DriveJson.objectOf(sent)
        val refreshToken = json.string("refresh_token") ?: return@withLock false
        // Google's consent page lets the person untick a scope. Without drive.file the token is useless for uploads.
        val scope = json.string("scope")
        if (scope != null && DriveSettings.SCOPE !in scope.split(' ')) return@withLock false

        vault.write(DriveVaultNames.REFRESH_TOKEN, refreshToken)
        vault.delete(DriveVaultNames.SIGN_IN_AGAIN)
        json.string("access_token")?.let { cache(it, json.long("expires_in")) }
        true
    }

    /** What is connected, from what the vault holds. No request is made. */
    fun connection(): DestinationConnection = when {
        vault.read(DriveVaultNames.REFRESH_TOKEN) != null -> DestinationConnection.Connected(account = null)
        vault.read(DriveVaultNames.SIGN_IN_AGAIN) != null -> DestinationConnection.SignInAgain
        else -> DestinationConnection.NotConnected
    }

    /**
     * Forgets the sign-in. The stored tokens are deleted first, so nothing more can be sent even if the revoke below
     * never arrives; then Google is asked to revoke the grant, as a courtesy whose outcome changes nothing here.
     */
    suspend fun disconnect() {
        val refreshToken = mutex.withLock {
            val stored = vault.read(DriveVaultNames.REFRESH_TOKEN)
            vault.delete(DriveVaultNames.REFRESH_TOKEN)
            vault.delete(DriveVaultNames.SIGN_IN_AGAIN)
            clearPending()
            cached = null
            stored
        }
        if (refreshToken != null) postForm(settings.revokeEndpoint, listOf("token" to refreshToken))
    }

    override suspend fun accessToken(forceRefresh: Boolean, rejected: String?): AccessToken = mutex.withLock {
        val current = cached
        // A forced refresh is for the rejected token. When it has already been replaced by an earlier refresh, that token is used.
        val rejectedIsCurrent = rejected == null || current?.value == rejected
        if (current != null && current.expiresAtMillis > now() && (!forceRefresh || !rejectedIsCurrent)) {
            return@withLock AccessToken.Granted(current.value)
        }
        cached = null
        val refreshToken = vault.read(DriveVaultNames.REFRESH_TOKEN)
            ?: return@withLock AccessToken.Refused(UploadResult.NeedsSignIn)

        val result = postForm(
            settings.tokenEndpoint,
            listOf(
                "client_id" to settings.clientId,
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
            ),
        )
        when (result) {
            is EgressResult.Blocked -> AccessToken.Refused(UploadResult.Failed(DriveReasons.EGRESS_BLOCKED))
            is EgressResult.Failed -> AccessToken.Refused(UploadResult.Retry(DriveReasons.NETWORK))
            is EgressResult.Sent -> refreshed(result.value)
        }
    }

    private fun refreshed(reply: HttpReply): AccessToken {
        val json = DriveJson.objectOf(reply)
        if (reply.isSuccess) {
            val token = json.string("access_token")
                ?: return AccessToken.Refused(UploadResult.Retry(DriveReasons.BAD_REPLY))
            // Google rarely rotates the refresh token, but when it does the old one stops working.
            json.string("refresh_token")?.let { vault.write(DriveVaultNames.REFRESH_TOKEN, it) }
            cache(token, json.long("expires_in"))
            return AccessToken.Granted(token)
        }
        return when {
            reply.code == HTTP_BAD_REQUEST || reply.code == HTTP_UNAUTHORIZED -> {
                when (json.string("error")) {
                    // The person revoked the app, changed their password, or the grant expired: only a new sign-in helps.
                    "invalid_grant" -> {
                        vault.delete(DriveVaultNames.REFRESH_TOKEN)
                        vault.write(DriveVaultNames.SIGN_IN_AGAIN, "1")
                        AccessToken.Refused(UploadResult.NeedsSignIn)
                    }

                    "invalid_client", "unauthorized_client" -> {
                        AccessToken.Refused(UploadResult.Failed(DriveReasons.CLIENT_REFUSED))
                    }

                    else -> {
                        AccessToken.Refused(UploadResult.Failed(DriveReasons.REFUSED))
                    }
                }
            }

            reply.code == HTTP_TOO_MANY_REQUESTS -> {
                AccessToken.Refused(UploadResult.Retry(DriveReasons.RATE_LIMITED, DriveJson.retryAfterMillis(reply)))
            }

            reply.code >= HTTP_SERVER_ERROR -> {
                AccessToken.Refused(UploadResult.Retry(DriveReasons.UNAVAILABLE, DriveJson.retryAfterMillis(reply)))
            }

            else -> {
                AccessToken.Refused(UploadResult.Failed(DriveReasons.REFUSED))
            }
        }
    }

    /**
     * Keeps [token] until a minute before Google says it expires, so a request never starts with a token about to
     * lapse.
     */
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
                // Asking for a token twice is harmless, and the 401's error body says whether the client id or the sign-in is wrong.
                repeatable = true,
            ),
        )
    }

    private fun clearPending() = DriveVaultNames.PENDING.forEach(vault::delete)

    /** Compared in constant time, so the comparison does not tell an attacker how much of a guessed state was right. */
    private fun sameState(expected: String, returned: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), returned.toByteArray(Charsets.UTF_8))

    private companion object {
        const val FORM_TYPE = "application/x-www-form-urlencoded"
        const val DEFAULT_LIFETIME_SECONDS = 3_600L
        const val MILLIS_PER_SECOND = 1_000L
        const val EXPIRY_MARGIN_MILLIS = 60_000L
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500
    }
}
