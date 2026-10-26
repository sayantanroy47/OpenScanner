// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

/** The browser sign-in with PKCE, the code exchange and the refresh, against a loopback token endpoint (FR-SND-009). */
class DropboxAuthTest {
    private val server = FakeDropboxServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private var clock = 1_000_000L

    private fun auth(consent: EgressConsent = EgressConsent.Destinations, settings: DropboxSettings = server.settings()) =
        DropboxAuth(settings, vault, loopbackHttp(audit, consent), now = { clock })

    @After
    fun stop() = server.close()

    /** Plays the browser: Dropbox redirects back with [state] (the real one unless a test forges it). */
    private fun redirect(
        state: String? = vault.read(DropboxVaultNames.PENDING_STATE),
        code: String = server.expectedCode,
    ) {
        DropboxRedirect.record("db-${FakeDropboxServer.APP_KEY}://auth?state=$state&code=$code", vault)
    }

    @Test
    fun `the authorization url carries every parameter Dropbox needs, and no client secret`() {
        val url = auth().authorizationUrl()
        val query = UrlCodec.queryOf(url)

        assertThat(url).startsWith("${server.base}/auth?")
        assertThat(query["client_id"]).isEqualTo(FakeDropboxServer.APP_KEY)
        assertThat(query["redirect_uri"]).isEqualTo("db-${FakeDropboxServer.APP_KEY}://auth")
        assertThat(query["response_type"]).isEqualTo("code")
        assertThat(query["token_access_type"]).isEqualTo("offline")
        assertThat(query["code_challenge_method"]).isEqualTo("S256")
        assertThat(query["state"]).isNotEmpty()
        assertThat(query).doesNotContainKey("client_secret")
        assertThat(url).doesNotContain(" ")
    }

    @Test
    fun `the redirect uri is the app key's scheme with the auth host`() {
        assertThat(DropboxSettings(appKey = "ABC").redirectUri).isEqualTo("db-abc://auth")
        assertThat(DropboxSettings(appKey = "").redirectScheme).isEqualTo(DropboxSettings.UNCONFIGURED_SCHEME)
        assertThat(DropboxSettings(appKey = "").isConfigured).isFalse()
    }

    @Test
    fun `starting a sign-in stores the verifier and the state, and the challenge is the verifier's`() {
        val query = UrlCodec.queryOf(auth().authorizationUrl())

        val verifier = vault.read(DropboxVaultNames.PENDING_VERIFIER)
        assertThat(verifier).hasLength(64)
        assertThat(query["code_challenge"]).isEqualTo(PkceChallenge.challengeFor(verifier!!))
        assertThat(vault.read(DropboxVaultNames.PENDING_STATE)).isEqualTo(query["state"])
    }

    @Test
    fun `starting again replaces the state and discards a stale reply`() {
        val auth = auth()
        val first = UrlCodec.queryOf(auth.authorizationUrl())["state"]
        redirect()

        val second = UrlCodec.queryOf(auth.authorizationUrl())["state"]

        assertThat(second).isNotEqualTo(first)
        assertThat(vault.read(DropboxVaultNames.PENDING_CODE)).isNull()
        assertThat(vault.read(DropboxVaultNames.PENDING_RETURNED_STATE)).isNull()
    }

    @Test
    fun `a state that does not match is refused and nothing is stored`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(state = "forged-state")

        // The forged redirect is ignored when it arrives, so the sign-in this app began is still waiting for the browser's answer.
        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(server.requestsTo("/token")).isEmpty()
        assertThat(vault.read(DropboxVaultNames.PENDING_VERIFIER)).isNotNull()
    }

    @Test
    fun `the right state exchanges the code with the verifier and keeps the refresh token`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val verifier = vault.read(DropboxVaultNames.PENDING_VERIFIER)
        redirect()

        assertThat(auth.finishConnect()).isTrue()

        val form = server.requestsTo("/token").single().form()
        assertThat(form["grant_type"]).isEqualTo("authorization_code")
        assertThat(form["code"]).isEqualTo(server.expectedCode)
        assertThat(form["code_verifier"]).isEqualTo(verifier)
        assertThat(form["client_id"]).isEqualTo(FakeDropboxServer.APP_KEY)
        assertThat(form["redirect_uri"]).isEqualTo("db-${FakeDropboxServer.APP_KEY}://auth")
        assertThat(form).doesNotContainKey("client_secret")
        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDropboxServer.REFRESH_TOKEN)
        DropboxVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `the access token from the exchange is used without a refresh`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()

        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Granted("access-1"))
        assertThat(server.requestsTo("/token")).hasSize(1)
    }

    @Test
    fun `finishing before the browser came back changes nothing`() = runTest {
        val auth = auth()
        auth.authorizationUrl()

        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(DropboxVaultNames.PENDING_VERIFIER)).isNotNull()
        assertThat(vault.read(DropboxVaultNames.PENDING_STATE)).isNotNull()
    }

    @Test
    fun `an error from the consent page ends the sign-in`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val state = vault.read(DropboxVaultNames.PENDING_STATE)
        DropboxRedirect.record("db-${FakeDropboxServer.APP_KEY}://auth?error=access_denied&state=$state", vault)

        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).isEmpty()
        DropboxVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
    }

    @Test
    fun `a redirect with no sign-in started is ignored`() {
        assertThat(DropboxRedirect.record("db-x://auth?code=c&state=s", vault)).isFalse()
        assertThat(vault.values).isEmpty()
    }

    @Test
    fun `a code Dropbox refuses connects nothing, and cannot be tried twice`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(code = "wrong-code")

        assertThat(auth.finishConnect()).isFalse()
        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).hasSize(1)
        assertThat(auth.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun `the access token is cached until it nearly expires, then refreshed`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        val auth = auth()

        val first = auth.accessToken(forceRefresh = false)
        val second = auth.accessToken(forceRefresh = false)
        clock += 14_340_000L
        val third = auth.accessToken(forceRefresh = false)

        assertThat(first).isEqualTo(AccessToken.Granted("access-1"))
        assertThat(second).isEqualTo(first)
        assertThat(third).isEqualTo(AccessToken.Granted("access-2"))
        val refresh = server.requestsTo("/token").first().form()
        assertThat(refresh["grant_type"]).isEqualTo("refresh_token")
        assertThat(refresh["refresh_token"]).isEqualTo(FakeDropboxServer.REFRESH_TOKEN)
        assertThat(refresh).doesNotContainKey("client_secret")
    }

    @Test
    fun `a refresh does not rotate the refresh token, so the stored one is kept`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        val auth = auth()

        auth.accessToken(forceRefresh = true)
        auth.accessToken(forceRefresh = true)

        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDropboxServer.REFRESH_TOKEN)
    }

    @Test
    fun `invalid_grant means sign in again`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, "revoked-token")
        val auth = auth()

        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))

        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun `signing in again clears the sign-in-again state`() = runTest {
        vault.write(DropboxVaultNames.SIGN_IN_AGAIN, "1")
        val auth = auth()
        auth.authorizationUrl()
        redirect()

        auth.finishConnect()

        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected(null))
        assertThat(vault.read(DropboxVaultNames.SIGN_IN_AGAIN)).isNull()
    }

    @Test
    fun `the remembered account name is shown when connected`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()

        auth.rememberAccount("Ada Lovelace")

        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected("Ada Lovelace"))
    }

    @Test
    fun `without a refresh token no request is made`() = runTest {
        assertThat(auth().accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a refresh without consent is blocked and recorded as blocked`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)

        val token = auth(consent = EgressConsent.None).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED)))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.BLOCKED)
    }

    @Test
    fun `a token endpoint that is down asks for a retry and keeps the sign-in`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(503, """{"error":"backend"}""") }

        val token = auth().accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Retry(DropboxReasons.UNAVAILABLE)))
        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDropboxServer.REFRESH_TOKEN)
    }

    @Test
    fun `an unreachable token endpoint asks for a retry and keeps the sign-in`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        val settings = server.settings()
        server.close()

        val token = auth(settings = settings).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Retry(DropboxReasons.NETWORK)))
        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDropboxServer.REFRESH_TOKEN)
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun `a refused app key is a failure, not a sign-in problem`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(400, """{"error":"invalid_client"}""") }

        val token = auth().accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed(DropboxReasons.CLIENT_REFUSED)))
        assertThat(vault.read(DropboxVaultNames.REFRESH_TOKEN)).isNotNull()
    }

    @Test
    fun `every sign-in request is in the ledger as destination auth`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()
        auth.accessToken(forceRefresh = true)

        val entries = audit.entries()
        assertThat(entries).hasSize(2)
        assertThat(entries.map { it.purpose }.toSet()).containsExactly(EgressPurpose.DESTINATION_AUTH)
        assertThat(entries.map { it.outcome }.toSet()).containsExactly(EgressOutcome.ALLOWED)
        assertThat(entries.map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    @Test
    fun `disconnecting deletes the tokens and the account, and nothing more is sent`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        vault.write(DropboxVaultNames.ACCOUNT, "Ada Lovelace")
        vault.write(DropboxVaultNames.PENDING_STATE, "s")
        val auth = auth()
        auth.accessToken(forceRefresh = false)

        auth.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))
    }
}
