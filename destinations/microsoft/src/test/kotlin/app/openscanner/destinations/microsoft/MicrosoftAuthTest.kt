// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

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

/**
 * The browser sign-in with PKCE, the code exchange, the refresh and the errors, against a loopback token endpoint
 * (FR-SND-009).
 */
class MicrosoftAuthTest {
    private val server = FakeGraphServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private var clock = 1_000_000L
    private val settings = server.settings()

    private fun auth(
        sign: MicrosoftSignIn = MicrosoftSignIn.ONEDRIVE,
        consent: EgressConsent = EgressConsent.Destinations,
    ) = MicrosoftAuth(sign, settings, vault, loopbackHttp(audit, consent), now = { clock })

    private fun refreshName(sign: MicrosoftSignIn = MicrosoftSignIn.ONEDRIVE) =
        sign.vaultName(MicrosoftAuth.REFRESH_TOKEN)

    @After
    fun stop() = server.close()

    /** Plays the browser: Microsoft redirects back with [state] (the real one unless a test forges it). */
    private fun redirect(
        state: String? = vault.read(MicrosoftVaultNames.PENDING_STATE),
        code: String = server.expectedCode,
    ) {
        MicrosoftRedirect.record("${settings.redirectUri}?state=$state&code=$code", vault)
    }

    @Test
    fun `the sign-in url carries the scopes, the redirect and the challenge`() {
        val url = auth().authorizationUrl()
        val query = UrlCodec.queryOf(url)

        assertThat(url).startsWith("${server.base}/authorize?")
        assertThat(query["client_id"]).isEqualTo(FakeGraphServer.CLIENT_ID)
        assertThat(query["redirect_uri"]).isEqualTo("msal11111111-2222-3333-4444-555555555555://auth")
        assertThat(query["response_type"]).isEqualTo("code")
        assertThat(query["scope"]).isEqualTo("offline_access User.Read Files.ReadWrite.AppFolder")
        assertThat(query["code_challenge_method"]).isEqualTo("S256")
        val verifier = vault.read(MicrosoftVaultNames.PENDING_VERIFIER)!!
        assertThat(query["code_challenge"]).isEqualTo(PkceChallenge.challengeFor(verifier))
        assertThat(query["state"]).isEqualTo(vault.read(MicrosoftVaultNames.PENDING_STATE))
        assertThat(vault.read(MicrosoftVaultNames.PENDING_KIND)).isEqualTo("microsoft.onedrive")
    }

    @Test
    fun `the right state exchanges the code with the verifier and keeps the refresh token`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        val verifier = vault.read(MicrosoftVaultNames.PENDING_VERIFIER)
        redirect()

        assertThat(auth.finishConnect()).isTrue()

        val form = server.requestsTo("/token").single().form()
        assertThat(form["grant_type"]).isEqualTo("authorization_code")
        assertThat(form["code"]).isEqualTo(server.expectedCode)
        assertThat(form["code_verifier"]).isEqualTo(verifier)
        assertThat(form["client_id"]).isEqualTo(FakeGraphServer.CLIENT_ID)
        assertThat(form["redirect_uri"]).isEqualTo(settings.redirectUri)
        assertThat(vault.read(refreshName())).isEqualTo(FakeGraphServer.REFRESH_TOKEN)
        MicrosoftVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
        assertThat(auth.state()).isEqualTo(DestinationConnection.Connected(account = null))
    }

    @Test
    fun `the access token from the exchange is used without a refresh`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()

        assertThat(auth.token(forceRefresh = false)).isEqualTo(MicrosoftToken.Granted("access-1"))
        assertThat(server.requestsTo("/token")).hasSize(1)
    }

    @Test
    fun `a state that does not match is refused and nothing is stored`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect(state = "forged-state")

        // The forged redirect is ignored when it arrives, so the sign-in this app began is still waiting for the browser's answer.
        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(refreshName())).isNull()
        assertThat(server.requestsTo("/token")).isEmpty()
        assertThat(vault.read(MicrosoftVaultNames.PENDING_VERIFIER)).isNotNull()
    }

    @Test
    fun `finishing before the browser came back changes nothing`() = runTest {
        val auth = auth()
        auth.authorizationUrl()

        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(MicrosoftVaultNames.PENDING_VERIFIER)).isNotNull()
        assertThat(vault.read(MicrosoftVaultNames.PENDING_STATE)).isNotNull()
    }

    @Test
    fun `an error from the sign-in page ends the sign-in`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        MicrosoftRedirect.record(
            "${settings.redirectUri}?error=access_denied&state=${vault.read(MicrosoftVaultNames.PENDING_STATE)}",
            vault,
        )

        assertThat(auth.finishConnect()).isFalse()

        assertThat(server.requestsTo("/token")).isEmpty()
        MicrosoftVaultNames.PENDING.forEach { assertThat(vault.read(it)).isNull() }
    }

    @Test
    fun `a grant without the scope the upload needs is not kept`() = runTest {
        server.grantedScope = "offline_access User.Read"
        val auth = auth()
        auth.authorizationUrl()
        redirect()

        assertThat(auth.finishConnect()).isFalse()

        assertThat(vault.read(refreshName())).isNull()
    }

    @Test
    fun `a full scope URI from the token reply counts as the scope`() = runTest {
        server.grantedScope = "https://graph.microsoft.com/Files.ReadWrite.AppFolder offline_access"
        val auth = auth()
        auth.authorizationUrl()
        redirect()

        assertThat(auth.finishConnect()).isTrue()
    }

    @Test
    fun `a sign-in begun by another destination is left for that destination`() = runTest {
        auth(MicrosoftSignIn.SHAREPOINT).authorizationUrl()
        redirect()

        assertThat(auth().finishConnect()).isFalse()
        assertThat(server.requestsTo("/token")).isEmpty()
        assertThat(vault.read(MicrosoftVaultNames.PENDING_CODE)).isNotNull()

        assertThat(auth(MicrosoftSignIn.SHAREPOINT).finishConnect()).isTrue()
        assertThat(vault.read(refreshName(MicrosoftSignIn.SHAREPOINT))).isEqualTo(FakeGraphServer.REFRESH_TOKEN)
        assertThat(vault.read(refreshName())).isNull()
    }

    @Test
    fun `the access token is cached until it nearly expires, then refreshed`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        val auth = auth()

        val first = auth.token(forceRefresh = false)
        val second = auth.token(forceRefresh = false)
        clock += 3_599_000L
        val third = auth.token(forceRefresh = false)

        assertThat(first).isEqualTo(MicrosoftToken.Granted("access-1"))
        assertThat(second).isEqualTo(first)
        assertThat(third).isEqualTo(MicrosoftToken.Granted("access-2"))
        val refresh = server.requestsTo("/token").first().form()
        assertThat(refresh["grant_type"]).isEqualTo("refresh_token")
        assertThat(refresh["refresh_token"]).isEqualTo(FakeGraphServer.REFRESH_TOKEN)
        assertThat(refresh["scope"]).isEqualTo("offline_access User.Read Files.ReadWrite.AppFolder")
    }

    @Test
    fun `a forced refresh fetches a new token`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        val auth = auth()
        auth.token(forceRefresh = false)

        assertThat(auth.token(forceRefresh = true)).isEqualTo(MicrosoftToken.Granted("access-2"))
    }

    @Test
    fun `invalid_grant means sign in again`() = runTest {
        vault.write(refreshName(), "revoked-token")
        val auth = auth()

        assertThat(auth.token(forceRefresh = false)).isEqualTo(MicrosoftToken.Refused(UploadResult.NeedsSignIn))

        assertThat(vault.read(refreshName())).isNull()
        assertThat(auth.state()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun `without a refresh token no request is made`() = runTest {
        assertThat(auth().token(forceRefresh = false)).isEqualTo(MicrosoftToken.Refused(UploadResult.NeedsSignIn))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a token endpoint that is down asks for a retry and keeps the sign-in`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(503, """{"error":"temporarily_unavailable"}""") }

        val token = auth().token(forceRefresh = false)

        assertThat(token).isEqualTo(MicrosoftToken.Refused(UploadResult.Retry(MicrosoftReasons.UNAVAILABLE)))
        assertThat(vault.read(refreshName())).isEqualTo(FakeGraphServer.REFRESH_TOKEN)
    }

    @Test
    fun `an unreachable token endpoint asks for a retry and keeps the sign-in`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        server.close()

        val token = auth().token(forceRefresh = false)

        assertThat(token).isEqualTo(MicrosoftToken.Refused(UploadResult.Retry(MicrosoftReasons.NETWORK)))
        assertThat(vault.read(refreshName())).isEqualTo(FakeGraphServer.REFRESH_TOKEN)
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun `a refused client id is a failure, not a sign-in problem`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        server.fault(matches = { it.path == "/token" }) { server.json(401, """{"error":"invalid_client"}""") }

        val token = auth().token(forceRefresh = false)

        assertThat(token).isEqualTo(MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED)))
        assertThat(vault.read(refreshName())).isNotNull()
    }

    @Test
    fun `a refresh without consent is blocked and recorded as blocked`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)

        val token = auth(consent = EgressConsent.None).token(forceRefresh = false)

        assertThat(token).isEqualTo(MicrosoftToken.Refused(UploadResult.Failed(MicrosoftReasons.EGRESS_BLOCKED)))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().single().outcome).isEqualTo(EgressOutcome.BLOCKED)
    }

    @Test
    fun `every sign-in request is in the ledger as destination auth`() = runTest {
        val auth = auth()
        auth.authorizationUrl()
        redirect()
        auth.finishConnect()
        auth.token(forceRefresh = true)

        val entries = audit.entries()
        assertThat(entries).hasSize(2)
        assertThat(entries.map { it.purpose }.toSet()).containsExactly(EgressPurpose.DESTINATION_AUTH)
        assertThat(entries.map { it.outcome }.toSet()).containsExactly(EgressOutcome.ALLOWED)
        assertThat(entries.map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    @Test
    fun `disconnecting deletes the tokens and the account name`() = runTest {
        vault.write(refreshName(), FakeGraphServer.REFRESH_TOKEN)
        vault.write(MicrosoftSignIn.ONEDRIVE.vaultName(MicrosoftAuth.ACCOUNT), "person@example.com")
        val auth = auth()
        auth.token(forceRefresh = false)

        auth.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(auth.token(forceRefresh = false)).isEqualTo(MicrosoftToken.Refused(UploadResult.NeedsSignIn))
        assertThat(auth.state()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(server.requestsTo("/revoke")).isEmpty()
    }
}
