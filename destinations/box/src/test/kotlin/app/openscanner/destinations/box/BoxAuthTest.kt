// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

/** The browser sign-in, the code exchange and the rotating refresh tokens, against a loopback token endpoint (FR-SND-009). */
class BoxAuthTest {
    private val server = FakeBoxServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private var clock = 1_000_000L

    private fun auth(consent: EgressConsent = EgressConsent.Destinations, settings: BoxSettings = server.settings()) =
        BoxAuth(settings, vault, loopbackHttp(audit, consent), now = { clock })

    @After
    fun stop() = server.close()

    /** Plays the browser: Box redirects back with [state] (the real one unless a test forges it). */
    private fun redirect(state: String? = vault.read(BoxVaultNames.PENDING_STATE), code: String = server.expectedCode) {
        BoxRedirect.record("boxsdk-${FakeBoxServer.CLIENT_ID}://auth?state=$state&code=$code", vault)
    }

    @Test
    fun `the authorization url carries the client id, PKCE and the state, and never the secret`() {
        val url = auth().authorizationUrl()
        val query = UrlCodec.queryOf(url)

        assertThat(url).startsWith("${server.base}/auth?")
        assertThat(query["client_id"]).isEqualTo(FakeBoxServer.CLIENT_ID)
        assertThat(query["redirect_uri"]).isEqualTo("boxsdk-${FakeBoxServer.CLIENT_ID}://auth")
        assertThat(query["response_type"]).isEqualTo("code")
        assertThat(query["code_challenge_method"]).isEqualTo("S256")
        assertThat(query["code_challenge"]).isNotEmpty()
        assertThat(query["state"]).isNotEmpty()
        assertThat(query).doesNotContainKey("client_secret")
    }

    @Test
    fun `the redirect scheme is the client id's, and a build without a secret is not configured`() {
        assertThat(BoxSettings(clientId = "ABC", clientSecret = "s").redirectUri).isEqualTo("boxsdk-abc://auth")
        assertThat(BoxSettings(clientId = "", clientSecret = "s").redirectScheme).isEqualTo(BoxSettings.UNCONFIGURED_SCHEME)
        assertThat(BoxSettings(clientId = "ABC", clientSecret = "").isConfigured).isFalse()
        assertThat(BoxSettings(clientId = "", clientSecret = "s").isConfigured).isFalse()
        assertThat(BoxSettings(clientId = "ABC", clientSecret = "s").isConfigured).isTrue()
    }

    @Test
    fun `the right state exchanges the code with the verifier and the secret, and keeps the refresh token`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val verifier = vault.read(BoxVaultNames.PENDING_VERIFIER)
        redirect()

        assertThat(auth.finishConnect()).isTrue()

        val form = server.requestsTo("/token").single().form()
        assertThat(form["grant_type"]).isEqualTo("authorization_code")
        assertThat(form["code"]).isEqualTo(server.expectedCode)
        assertThat(form["code_verifier"]).isEqualTo(verifier)
        assertThat(form["client_id"]).isEqualTo(FakeBoxServer.CLIENT_ID)
        assertThat(form["client_secret"]).isEqualTo(FakeBoxServer.CLIENT_SECRET)
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isEqualTo("refresh-1")
        BoxVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `a state that does not match is refused and nothing is stored`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(state = "forged-state")

        // The forged redirect is ignored when it arrives, so the sign-in this app began is still waiting for the browser's answer.
        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).isEmpty()
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(vault.read(BoxVaultNames.PENDING_VERIFIER)).isNotNull()
    }

    @Test
    fun `a code Box refuses connects nothing, and cannot be tried twice`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(code = "wrong-code")

        assertThat(auth.finishConnect()).isFalse()
        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).hasSize(1)
        assertThat(auth.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun `a redirect with an error ends the sign-in`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val state = vault.read(BoxVaultNames.PENDING_STATE)
        BoxRedirect.record("boxsdk-${FakeBoxServer.CLIENT_ID}://auth?error=access_denied&state=$state", vault)

        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).isEmpty()
        BoxVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
    }

    @Test
    fun `every refresh spends the refresh token it was given and stores the one Box returns`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val auth = auth()

        auth.accessToken(forceRefresh = true)
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isEqualTo("refresh-1")
        auth.accessToken(forceRefresh = true)

        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isEqualTo("refresh-2")
        assertThat(server.validRefreshTokens).containsExactly("refresh-2")
        assertThat(server.requestsTo("/token").map { it.form()["refresh_token"] })
            .containsExactly(FakeBoxServer.REFRESH_TOKEN, "refresh-1").inOrder()
    }

    @Test
    fun `a spent refresh token is refused, and the person is asked to sign in again`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val auth = auth()
        auth.accessToken(forceRefresh = true)
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)

        assertThat(auth.accessToken(forceRefresh = true)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))

        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun `the access token from the exchange is used until it nearly expires, then refreshed`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val auth = auth()

        val first = auth.accessToken(forceRefresh = false)
        val second = auth.accessToken(forceRefresh = false)
        clock += 3_540_000L
        val third = auth.accessToken(forceRefresh = false)

        assertThat(first).isEqualTo(AccessToken.Granted("access-1"))
        assertThat(second).isEqualTo(first)
        assertThat(third).isEqualTo(AccessToken.Granted("access-2"))
        assertThat(server.requestsTo("/token")).hasSize(2)
    }

    @Test
    fun `a refresh request carries the client id and secret`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)

        auth().accessToken(forceRefresh = false)

        val form = server.requestsTo("/token").single().form()
        assertThat(form["grant_type"]).isEqualTo("refresh_token")
        assertThat(form["client_secret"]).isEqualTo(FakeBoxServer.CLIENT_SECRET)
    }

    @Test
    fun `invalid_grant on a refresh means sign in again`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, "revoked-token")
        val auth = auth()

        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))

        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun `a refused client id or secret is a failure, not a sign-in problem`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(401, """{"error":"invalid_client"}""") }

        val token = auth().accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed(BoxReasons.CLIENT_REFUSED)))
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isNotNull()
    }

    @Test
    fun `a token endpoint that is down asks for a retry and keeps the sign-in`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(503, "{}") }

        assertThat(auth().accessToken(forceRefresh = false))
            .isEqualTo(AccessToken.Refused(UploadResult.Retry(BoxReasons.UNAVAILABLE)))
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeBoxServer.REFRESH_TOKEN)
    }

    @Test
    fun `an unreachable token endpoint asks for a retry and keeps the sign-in`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val settings = server.settings()
        server.close()

        val token = auth(settings = settings).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Retry(BoxReasons.NETWORK)))
        assertThat(vault.read(BoxVaultNames.REFRESH_TOKEN)).isEqualTo(FakeBoxServer.REFRESH_TOKEN)
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun `a refresh without consent is blocked and recorded as blocked`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)

        val token = auth(consent = EgressConsent.None).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED)))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.BLOCKED)
    }

    @Test
    fun `the account name read after the sign-in is shown when connected`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()

        auth.rememberAccount("Ada Lovelace")

        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected("Ada Lovelace"))
    }

    @Test
    fun `disconnecting revokes the refresh token and deletes every stored value`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        vault.write(BoxVaultNames.ACCOUNT, "Ada Lovelace")
        vault.write(BoxVaultNames.PENDING_STATE, "s")
        val auth = auth()

        auth.disconnect()

        val revoke = server.requestsTo("/revoke").single().form()
        assertThat(revoke["token"]).isEqualTo(FakeBoxServer.REFRESH_TOKEN)
        assertThat(revoke["client_secret"]).isEqualTo(FakeBoxServer.CLIENT_SECRET)
        assertThat(vault.values).isEmpty()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))
    }
}
