// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.core.security.SecretVault
import app.openscanner.destinations.box.BoxJson.long
import app.openscanner.destinations.box.BoxJson.string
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

/** Where [BoxClient] gets its access token. [forceRefresh] is set after a 401, when the cached token was rejected. */
internal interface AccessTokenSource {
    /**
     * [forceRefresh] is set after a 401, and [rejected] is the token that was refused. A forced refresh is for that token only: when another
     * request has already replaced it, the new token is returned, so two requests refused together cost one refresh.
     */
    suspend fun accessToken(forceRefresh: Boolean, rejected: String? = null): AccessToken
}

/**
 * Signing in to Box with the authorization-code flow, through the person's browser (FR-SND-009).
 *
 * Box's token endpoint takes the client id and the client secret, so both are sent on every token request, and PKCE is sent as well.
 * Box rotates the refresh token: every refresh returns a new one and the old one stops working, so the new one is always written to
 * the vault before the access token is used. A refresh that is lost in transit leaves the old refresh token spent, and the person is
 * asked to sign in again; that is the cost of rotation, and it is stated in the phase document.
 *
 * 1. [authorizationUrl] makes a [PkceChallenge] and a random `state`, keeps both in the [SecretVault], and returns the consent page;
 * 2. `BoxRedirectActivity` records the `code` and `state` Box sends back, without touching the network;
 * 3. [finishConnect] checks the state, exchanges the code with the verifier and the secret, and keeps the refresh token.
 */
internal class BoxAuth(
    private val settings: BoxSettings,
    private val vault: SecretVault,
    private val http: EgressHttp,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) : AccessTokenSource {
    private val mutex = Mutex()

    @Volatile
    private var cached: CachedToken? = null

    private class CachedToken(val value: String, val expiresAtMillis: Long)

    /** Starts a sign-in: a fresh verifier and state replace any earlier unfinished one, and a stale redirect is discarded. */
    fun authorizationUrl(): String {
        val pkce = PkceChallenge.generate(random)
        val state = PkceChallenge.randomToken(random)
        clearPending()
        vault.write(BoxVaultNames.PENDING_VERIFIER, pkce.verifier)
        vault.write(BoxVaultNames.PENDING_STATE, state)
        return UrlCodec.url(
            settings.authorizationEndpoint,
            listOf(
                "client_id" to settings.clientId,
                "redirect_uri" to settings.redirectUri,
                "response_type" to "code",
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
        val verifier = vault.read(BoxVaultNames.PENDING_VERIFIER)
        val expectedState = vault.read(BoxVaultNames.PENDING_STATE)
        val code = vault.read(BoxVaultNames.PENDING_CODE)
        val returnedState = vault.read(BoxVaultNames.PENDING_RETURNED_STATE)
        val error = vault.read(BoxVaultNames.PENDING_ERROR)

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
                "grant_type" to "authorization_code",
                "code" to code,
                "code_verifier" to verifier,
                "client_id" to settings.clientId,
                "client_secret" to settings.clientSecret,
            ),
        )
        val sent = (reply as? EgressResult.Sent)?.value ?: return@withLock false
        if (!sent.isSuccess) return@withLock false
        val json = BoxJson.objectOf(sent)
        val refreshToken = json.string("refresh_token") ?: return@withLock false

        vault.write(BoxVaultNames.REFRESH_TOKEN, refreshToken)
        vault.delete(BoxVaultNames.SIGN_IN_AGAIN)
        json.string("access_token")?.let { cache(it, json.long("expires_in")) }
        true
    }

    /** Keeps the account's name, read once after the sign-in, so the connection state needs no request. */
    fun rememberAccount(name: String) {
        vault.write(BoxVaultNames.ACCOUNT, name)
    }

    /** What is connected, from what the vault holds. No request is made. */
    fun connection(): DestinationConnection = when {
        vault.read(BoxVaultNames.REFRESH_TOKEN) != null -> {
            DestinationConnection.Connected(account = vault.read(BoxVaultNames.ACCOUNT))
        }

        vault.read(BoxVaultNames.SIGN_IN_AGAIN) != null -> {
            DestinationConnection.SignInAgain
        }

        else -> {
            DestinationConnection.NotConnected
        }
    }

    /**
     * Forgets the sign-in. The stored tokens are deleted first, so nothing more can be sent even if the revoke below never arrives;
     * then Box is asked to revoke the grant, as a courtesy whose outcome changes nothing here.
     */
    suspend fun disconnect() {
        val refreshToken = mutex.withLock {
            val stored = vault.read(BoxVaultNames.REFRESH_TOKEN)
            clearPending()
            vault.delete(BoxVaultNames.REFRESH_TOKEN)
            vault.delete(BoxVaultNames.SIGN_IN_AGAIN)
            vault.delete(BoxVaultNames.ACCOUNT)
            cached = null
            stored
        }
        if (refreshToken != null) {
            postForm(
                settings.revokeEndpoint,
                listOf(
                    "client_id" to settings.clientId,
                    "client_secret" to settings.clientSecret,
                    "token" to refreshToken,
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
        val refreshToken = vault.read(BoxVaultNames.REFRESH_TOKEN)
            ?: return@withLock AccessToken.Refused(UploadResult.NeedsSignIn)

        val result = postForm(
            settings.tokenEndpoint,
            listOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "client_id" to settings.clientId,
                "client_secret" to settings.clientSecret,
            ),
        )
        when (result) {
            is EgressResult.Blocked -> AccessToken.Refused(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
            is EgressResult.Failed -> AccessToken.Refused(UploadResult.Retry(BoxReasons.NETWORK))
            is EgressResult.Sent -> refreshed(result.value)
        }
    }

    private fun refreshed(reply: HttpReply): AccessToken {
        val json = BoxJson.objectOf(reply)
        if (reply.isSuccess) {
            val token = json.string("access_token")
                ?: return AccessToken.Refused(UploadResult.Retry(BoxReasons.BAD_REPLY))
            // Box has spent the old refresh token: the new one must be kept, or the next refresh is refused.
            json.string("refresh_token")?.let { vault.write(BoxVaultNames.REFRESH_TOKEN, it) }
            cache(token, json.long("expires_in"))
            return AccessToken.Granted(token)
        }
        return when {
            reply.code == HTTP_BAD_REQUEST || reply.code == HTTP_UNAUTHORIZED -> {
                when (json.string("error")) {
                    // The person revoked the app, or the refresh token was spent or expired: only a new sign-in helps.
                    "invalid_grant" -> {
                        vault.delete(BoxVaultNames.REFRESH_TOKEN)
                        vault.write(BoxVaultNames.SIGN_IN_AGAIN, "1")
                        AccessToken.Refused(UploadResult.NeedsSignIn)
                    }

                    "invalid_client", "unauthorized_client" -> {
                        AccessToken.Refused(UploadResult.Failed(BoxReasons.CLIENT_REFUSED))
                    }

                    // A 401 from the token endpoint is about the client (RFC 6749 §5.2). HttpURLConnection does not read a 401's body when
                    // the request streamed, which a refresh must (it is never sent twice), so the code alone has to say it.
                    else -> {
                        if (reply.code == HTTP_UNAUTHORIZED) {
                            AccessToken.Refused(UploadResult.Failed(BoxReasons.CLIENT_REFUSED))
                        } else {
                            AccessToken.Refused(UploadResult.Failed(BoxReasons.REFUSED))
                        }
                    }
                }
            }

            reply.code == HTTP_TOO_MANY_REQUESTS -> {
                AccessToken.Refused(UploadResult.Retry(BoxReasons.RATE_LIMITED, BoxJson.retryAfterMillis(reply)))
            }

            reply.code >= HTTP_SERVER_ERROR -> {
                AccessToken.Refused(UploadResult.Retry(BoxReasons.UNAVAILABLE, BoxJson.retryAfterMillis(reply)))
            }

            else -> {
                AccessToken.Refused(UploadResult.Failed(BoxReasons.REFUSED))
            }
        }
    }

    /** Keeps [token] until a minute before Box says it expires. */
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
                // Not repeatable: a refresh token is spent by the first request that reaches Box, so the connection must never send
                // the body a second time on its own. A lost reply then ends the attempt, and the next one refreshes again.
                repeatable = false,
            ),
        )
    }

    private fun clearPending() = BoxVaultNames.PENDING.forEach(vault::delete)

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
