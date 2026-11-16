// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.core.security.SecretVault
import app.openscanner.destinations.microsoft.MicrosoftJson.long
import app.openscanner.destinations.microsoft.MicrosoftJson.string
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom

/** An access token for one Graph request, or why there is none and what the upload should report instead. */
internal sealed interface MicrosoftToken {
    data class Granted(val value: String) : MicrosoftToken

    data class Refused(val result: UploadResult) : MicrosoftToken
}

/**
 * Signing in to one Microsoft sign-in with the authorization-code flow and PKCE, through the person's browser
 * (FR-SND-009).
 *
 * The flow, the same one Drive uses (phase 2.4):
 * 1. [authorizationUrl] makes a [PkceChallenge] and a random `state`, keeps both in the [SecretVault], and returns the
 * sign-in page's
 *    address for the browser;
 * 2. `MicrosoftRedirectActivity` records the `code` and `state` Microsoft sends back, without touching the network;
 * 3. [finishConnect] checks the state, exchanges the code with the verifier, and keeps the refresh token in the vault.
 *
 * Microsoft's v2 endpoints are used with no client secret: a public client. The access token lives only in memory, with
 * its expiry,
 * and is refreshed from the stored refresh token when it runs out. Every request goes through [EgressHttp] as
 * [EgressPurpose.DESTINATION_AUTH], so each one is in the egress ledger. Each [MicrosoftSignIn] keeps its own tokens;
 * only the pending
 * sign-in is shared, because one redirect serves all three.
 */
internal class MicrosoftAuth(
    private val sign: MicrosoftSignIn,
    private val settings: MicrosoftSettings,
    private val vault: SecretVault,
    private val http: EgressHttp,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private val mutex = Mutex()

    @Volatile
    private var cached: CachedToken? = null

    private class CachedToken(val value: String, val expiresAtMillis: Long)

    /**
     * Starts a sign-in: a fresh verifier and state replace any earlier unfinished one, and anything a previous redirect
     * left behind is
     * discarded, so a stale code can never be exchanged with the new verifier.
     */
    fun authorizationUrl(): String {
        val pkce = PkceChallenge.generate(random)
        val state = PkceChallenge.randomToken(random)
        clearPending()
        vault.write(MicrosoftVaultNames.PENDING_KIND, sign.vaultPrefix)
        vault.write(MicrosoftVaultNames.PENDING_VERIFIER, pkce.verifier)
        vault.write(MicrosoftVaultNames.PENDING_STATE, state)
        return UrlCodec.url(
            settings.authorizationEndpoint,
            listOf(
                "client_id" to settings.clientId,
                "redirect_uri" to settings.redirectUri,
                "response_type" to "code",
                "response_mode" to "query",
                "scope" to sign.scopeParameter,
                "prompt" to "select_account",
                "code_challenge" to pkce.challenge,
                "code_challenge_method" to pkce.method,
                "state" to state,
            ),
        )
    }

    /**
     * Finishes the sign-in the browser returned from. Returns true when a refresh token was stored.
     *
     * Returns false and leaves the pending sign-in alone while the browser has not come back yet, or when the pending
     * sign-in belongs to
     * another of the three destinations. Otherwise the pending values are deleted before anything else happens,
     * whatever the outcome:
     * an authorization code is single-use, and a state that did not match means the redirect was not the one this app
     * asked for.
     */
    suspend fun finishConnect(): Boolean = mutex.withLock {
        if (vault.read(MicrosoftVaultNames.PENDING_KIND) != sign.vaultPrefix) return@withLock false
        val verifier = vault.read(MicrosoftVaultNames.PENDING_VERIFIER)
        val expectedState = vault.read(MicrosoftVaultNames.PENDING_STATE)
        val code = vault.read(MicrosoftVaultNames.PENDING_CODE)
        val returnedState = vault.read(MicrosoftVaultNames.PENDING_RETURNED_STATE)
        val error = vault.read(MicrosoftVaultNames.PENDING_ERROR)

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
                "client_id" to settings.clientId,
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to settings.redirectUri,
                "code_verifier" to verifier,
                "scope" to sign.scopeParameter,
            ),
        )
        val sent = (reply as? EgressResult.Sent)?.value ?: return@withLock false
        if (!sent.isSuccess) return@withLock false
        val json = MicrosoftJson.objectOf(sent)
        val refreshToken = json.string("refresh_token") ?: return@withLock false
        // The consent page lets the person untick a scope. Without the one the upload needs, the token is useless.
        if (!grants(json.string("scope"), sign.requiredScopes)) return@withLock false

        vault.write(sign.vaultName(REFRESH_TOKEN), refreshToken)
        vault.delete(sign.vaultName(SIGN_IN_AGAIN))
        json.string("access_token")?.let { cache(it, json.long("expires_in")) }
        true
    }

    /**
     * What is connected, from what the vault holds. No request is made; the account name is
     * [MicrosoftAccount.connection]'s job.
     */
    fun state(): DestinationConnection = when {
        vault.read(sign.vaultName(REFRESH_TOKEN)) != null -> {
            DestinationConnection.Connected(account = vault.read(sign.vaultName(ACCOUNT)))
        }

        vault.read(sign.vaultName(SIGN_IN_AGAIN)) != null -> {
            DestinationConnection.SignInAgain
        }

        else -> {
            DestinationConnection.NotConnected
        }
    }

    /** Keeps the account's name, once Microsoft has said it, so Settings does not ask Microsoft again. */
    fun rememberAccount(name: String) {
        vault.write(sign.vaultName(ACCOUNT), name)
    }

    /**
     * Forgets the sign-in. The stored tokens are deleted first, so nothing more can be sent. Microsoft's v2 endpoints
     * offer no revocation
     * for a public client, so the grant is removed by the person from their account's app permissions, which the
     * Settings row says.
     */
    suspend fun disconnect() = mutex.withLock {
        vault.delete(sign.vaultName(REFRESH_TOKEN))
        vault.delete(sign.vaultName(SIGN_IN_AGAIN))
        vault.delete(sign.vaultName(ACCOUNT))
        // The library or section chosen under this sign-in belongs to its account. A different account signed in later must not keep
        // sending to the old one, which it cannot reach, so the choice is forgotten with the account.
        when (sign) {
            MicrosoftSignIn.SHAREPOINT -> {
                vault.delete(MicrosoftVaultNames.SHAREPOINT_DRIVE_ID)
                vault.delete(MicrosoftVaultNames.SHAREPOINT_DRIVE_NAME)
            }

            MicrosoftSignIn.ONENOTE -> {
                vault.delete(MicrosoftVaultNames.ONENOTE_SECTION_ID)
                vault.delete(MicrosoftVaultNames.ONENOTE_SECTION_NAME)
                vault.delete(MicrosoftVaultNames.ONENOTE_DEFAULT_SECTION_ID)
            }
        }
        if (vault.read(MicrosoftVaultNames.PENDING_KIND) == sign.vaultPrefix) clearPending()
        cached = null
    }

    /**
     * The access token for one request. [forceRefresh] is set after a 401, and [rejected] is the token that was refused: a forced refresh is
     * for that token, so when another request has already replaced it the new token is returned rather than refreshing again.
     */
    suspend fun token(forceRefresh: Boolean, rejected: String? = null): MicrosoftToken = mutex.withLock {
        val current = cached
        val rejectedIsCurrent = rejected == null || current?.value == rejected
        if (current != null && current.expiresAtMillis > now() && (!forceRefresh || !rejectedIsCurrent)) {
            return@withLock MicrosoftToken.Granted(current.value)
        }
        cached = null
        val refreshToken = vault.read(sign.vaultName(REFRESH_TOKEN))
            ?: return@withLock MicrosoftToken.Refused(UploadResult.NeedsSignIn)

        val result = postForm(
            settings.tokenEndpoint,
            listOf(
                "client_id" to settings.clientId,
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "scope" to sign.scopeParameter,
            ),
        )
        when (result) {
            is EgressResult.Blocked -> MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.EGRESS_BLOCKED))
            is EgressResult.Failed -> MicrosoftToken.Refused(UploadResult.Retry(MicrosoftReasons.NETWORK))
            is EgressResult.Sent -> refreshed(result.value)
        }
    }

    private fun refreshed(reply: HttpReply): MicrosoftToken {
        val json = MicrosoftJson.objectOf(reply)
        if (reply.isSuccess) {
            val token = json.string("access_token")
                ?: return MicrosoftToken.Refused(UploadResult.Retry(MicrosoftReasons.BAD_REPLY))
            // Microsoft rotates the refresh token on some refreshes; the old one stops working when it does.
            json.string("refresh_token")?.let { vault.write(sign.vaultName(REFRESH_TOKEN), it) }
            cache(token, json.long("expires_in"))
            return MicrosoftToken.Granted(token)
        }
        return when {
            reply.code == HTTP_BAD_REQUEST || reply.code == HTTP_UNAUTHORIZED -> when (json.string("error")) {
                // The person revoked the grant, changed their password, or the sign-in expired: only a new sign-in
                // helps.
                "invalid_grant", "interaction_required" -> {
                    vault.delete(sign.vaultName(REFRESH_TOKEN))
                    vault.write(sign.vaultName(SIGN_IN_AGAIN), "1")
                    MicrosoftToken.Refused(UploadResult.NeedsSignIn)
                }

                "invalid_client", "unauthorized_client" -> {
                    MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED))
                }

                else -> {
                    MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.REFUSED))
                }
            }

            reply.code == HTTP_TOO_MANY_REQUESTS -> MicrosoftToken.Refused(
                UploadResult.Retry(MicrosoftReasons.RATE_LIMITED, MicrosoftJson.retryAfterMillis(reply)),
            )

            reply.code >= HTTP_SERVER_ERROR -> MicrosoftToken.Refused(
                UploadResult.Retry(MicrosoftReasons.UNAVAILABLE, MicrosoftJson.retryAfterMillis(reply)),
            )

            else -> MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.REFUSED))
        }
    }

    /**
     * Keeps [token] until a minute before Microsoft says it expires, so a request never starts with a token about to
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
                // Asking for a token twice is harmless, and the 401's error body says whether the client id or the
                // sign-in is wrong.
                repeatable = true,
            ),
        )
    }

    private fun clearPending() = MicrosoftVaultNames.PENDING.forEach(vault::delete)

    /**
     * Whether the granted `scope` of a token reply includes every required scope. Microsoft names a resource's scope
     * either bare
     * (`Files.ReadWrite.AppFolder`) or as a full URI, so only the last segment is compared, without case.
     */
    private fun grants(scope: String?, required: List<String>): Boolean {
        val granted = scope.orEmpty().split(' ')
            .filter(String::isNotBlank)
            .map { it.substringAfterLast('/').lowercase() }
            .toSet()
        return required.all { it.lowercase() in granted }
    }

    /** Compared in constant time, so the comparison does not tell an attacker how much of a guessed state was right. */
    private fun sameState(expected: String, returned: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), returned.toByteArray(Charsets.UTF_8))

    companion object {
        const val REFRESH_TOKEN = "refresh_token"
        const val SIGN_IN_AGAIN = "sign_in_again"
        const val ACCOUNT = "account"

        private const val FORM_TYPE = "application/x-www-form-urlencoded"
        private const val DEFAULT_LIFETIME_SECONDS = 3_600L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val EXPIRY_MARGIN_MILLIS = 60_000L
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVER_ERROR = 500
    }
}
