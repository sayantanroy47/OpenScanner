// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

/** The browser sign-in with PKCE, the code exchange and the refresh, against a loopback token endpoint (FR-SND-006). */
class DriveAuthTest {
    private val server = FakeDriveServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private var clock = 1_000_000L

    private fun auth(consent: EgressConsent = EgressConsent.Destinations, settings: DriveSettings = server.settings()) =
        DriveAuth(settings, vault, loopbackHttp(audit, consent), now = { clock })

    @After
    fun stop() = server.close()

    /** Plays the browser: Google redirects back with [state] (the real one unless a test forges it). */
    private fun redirect(
        state: String? = vault.read(DriveVaultNames.PENDING_STATE),
        code: String = server.expectedCode,
    ) {
        DriveRedirect.record("${server.settings().redirectUri}?state=$state&code=$code", vault)
    }

    @Test
    fun `the authorization url carries every parameter Google needs`() {
        val url = auth().authorizationUrl()
        val query = UrlCodec.queryOf(url)

        assertThat(url).startsWith("${server.base}/auth?")
        assertThat(query["client_id"]).isEqualTo(FakeDriveServer.CLIENT_ID)
        assertThat(query["redirect_uri"])
            .isEqualTo("com.googleusercontent.apps.123456789012-abcdefghijklmnop:/oauth2redirect")
        assertThat(query["response_type"]).isEqualTo("code")
        assertThat(query["scope"]).isEqualTo("https://www.googleapis.com/auth/drive.file")
        assertThat(query["access_type"]).isEqualTo("offline")
        assertThat(query["prompt"]).isEqualTo("consent")
        assertThat(query["code_challenge_method"]).isEqualTo("S256")
        assertThat(query["state"]).isNotEmpty()
    }

    @Test
    fun `the authorization url is percent encoded`() {
        val url = auth().authorizationUrl()

        assertThat(url)
            .contains("redirect_uri=com.googleusercontent.apps.123456789012-abcdefghijklmnop%3A%2Foauth2redirect")
        assertThat(url).contains("scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fdrive.file")
        assertThat(url).doesNotContain(" ")
    }

    @Test
    fun `starting a sign-in stores the verifier and the state, and the challenge is the verifier's`() {
        val query = UrlCodec.queryOf(auth().authorizationUrl())

        val verifier = vault.read(DriveVaultNames.PENDING_VERIFIER)
        assertThat(verifier).hasLength(64)
        assertThat(query["code_challenge"]).isEqualTo(PkceChallenge.challengeFor(verifier!!))
        assertThat(vault.read(DriveVaultNames.PENDING_STATE)).isEqualTo(query["state"])
    }

    @Test
    fun `starting again replaces the state and discards a stale reply`() {
        val auth = auth()
        val first = UrlCodec.queryOf(auth.authorizationUrl())["state"]
        redirect()

        val second = UrlCodec.queryOf(auth.authorizationUrl())["state"]

        assertThat(second).isNotEqualTo(first)
        assertThat(vault.read(DriveVaultNames.PENDING_CODE)).isNull()
        assertThat(vault.read(DriveVaultNames.PENDING_RETURNED_STATE)).isNull()
    }

    @Test
    fun `a state that does not match is refused and nothing is stored`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(state = "forged-state")

        // The forged redirect is ignored when it arrives, so the sign-in this app began is still waiting for the browser's answer.
        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(server.requestsTo("/token")).isEmpty()
        assertThat(vault.read(DriveVaultNames.PENDING_VERIFIER)).isNotNull()
    }

    @Test
    fun `the right state exchanges the code with the verifier and keeps the refresh token`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val verifier = vault.read(DriveVaultNames.PENDING_VERIFIER)
        redirect()

        assertThat(auth.finishConnect()).isTrue()

        val form = server.requestsTo("/token").single().form()
        assertThat(form["grant_type"]).isEqualTo("authorization_code")
        assertThat(form["code"]).isEqualTo(server.expectedCode)
        assertThat(form["code_verifier"]).isEqualTo(verifier)
        assertThat(form["client_id"]).isEqualTo(FakeDriveServer.CLIENT_ID)
        assertThat(form["redirect_uri"]).isEqualTo(server.settings().redirectUri)
        assertThat(server.requestsTo("/token").single().headers["content-type"])
            .isEqualTo("application/x-www-form-urlencoded")
        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDriveServer.REFRESH_TOKEN)
        DriveVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `the access token from the exchange is used without a refresh`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()

        val token = auth.accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Granted("access-1"))
        assertThat(server.requestsTo("/token")).hasSize(1)
    }

    @Test
    fun `finishing before the browser came back changes nothing`() = runTest {
        val auth = auth()
        auth.authorizationUrl()

        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(DriveVaultNames.PENDING_VERIFIER)).isNotNull()
        assertThat(vault.read(DriveVaultNames.PENDING_STATE)).isNotNull()
    }

    @Test
    fun `an error from the consent page ends the sign-in`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        DriveRedirect.record("x:/oauth2redirect?error=access_denied&state=${vault.read(DriveVaultNames.PENDING_STATE)}", vault)

        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).isEmpty()
        DriveVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
    }

    @Test
    fun `finishing with no sign-in started does nothing`() = runTest {
        assertThat(auth().finishConnect()).isFalse()
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a grant without the drive file scope is not kept`() = runTest {
        server.grantedScope = "openid"
        val auth = auth()
        auth.authorizationUrl()
        redirect()

        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isNull()
    }

    @Test
    fun `a code Google refuses connects nothing, and cannot be tried twice`() = runTest {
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
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        val auth = auth()

        val first = auth.accessToken(forceRefresh = false)
        val second = auth.accessToken(forceRefresh = false)
        clock += 3_599_000L
        val third = auth.accessToken(forceRefresh = false)

        assertThat(first).isEqualTo(AccessToken.Granted("access-1"))
        assertThat(second).isEqualTo(first)
        assertThat(third).isEqualTo(AccessToken.Granted("access-2"))
        val refresh = server.requestsTo("/token").first().form()
        assertThat(refresh["grant_type"]).isEqualTo("refresh_token")
        assertThat(refresh["refresh_token"]).isEqualTo(FakeDriveServer.REFRESH_TOKEN)
    }

    @Test
    fun `a forced refresh fetches a new token`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        val auth = auth()
        auth.accessToken(forceRefresh = false)

        assertThat(auth.accessToken(forceRefresh = true)).isEqualTo(AccessToken.Granted("access-2"))
    }

    @Test
    fun `invalid_grant means sign in again`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, "revoked-token")
        val auth = auth()

        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))

        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isNull()
        assertThat(auth.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun `signing in again clears the sign-in-again state`() = runTest {
        vault.write(DriveVaultNames.SIGN_IN_AGAIN, "1")
        val auth = auth()
        auth.authorizationUrl()
        redirect()

        auth.finishConnect()

        assertThat(auth.connection()).isEqualTo(DestinationConnection.Connected(null))
        assertThat(vault.read(DriveVaultNames.SIGN_IN_AGAIN)).isNull()
    }

    @Test
    fun `without a refresh token no request is made`() = runTest {
        assertThat(auth().accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a refresh without consent is blocked and recorded as blocked`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)

        val token = auth(consent = EgressConsent.None).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed("egress_blocked")))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.BLOCKED)
    }

    @Test
    fun `a token endpoint that is down asks for a retry`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(503, """{"error":"backend"}""") }

        val token = auth().accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Retry(DriveReasons.UNAVAILABLE)))
        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDriveServer.REFRESH_TOKEN)
    }

    @Test
    fun `an unreachable token endpoint asks for a retry and keeps the sign-in`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        val settings = server.settings()
        server.close()

        val token = auth(settings = settings).accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Retry(DriveReasons.NETWORK)))
        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isEqualTo(FakeDriveServer.REFRESH_TOKEN)
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun `a refused client id is a failure, not a sign-in problem`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(401, """{"error":"invalid_client"}""") }

        val token = auth().accessToken(forceRefresh = false)

        assertThat(token).isEqualTo(AccessToken.Refused(UploadResult.Failed(DriveReasons.CLIENT_REFUSED)))
        assertThat(vault.read(DriveVaultNames.REFRESH_TOKEN)).isNotNull()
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
    fun `disconnecting deletes the tokens and revokes the grant`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        vault.write(DriveVaultNames.PENDING_STATE, "s")
        val auth = auth()
        auth.accessToken(forceRefresh = false)

        auth.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(server.requestsTo("/revoke").single().form()["token"]).isEqualTo(FakeDriveServer.REFRESH_TOKEN)
        assertThat(auth.accessToken(forceRefresh = false)).isEqualTo(AccessToken.Refused(UploadResult.NeedsSignIn))
        assertThat(auth.connection()).isEqualTo(DestinationConnection.NotConnected)
    }
}
