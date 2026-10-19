// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * OneDrive as a destination, the sign-in it shares its redirect with, and what the build's client id decides
 * (FR-SND-009, D1, D6).
 */
class MicrosoftDestinationsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeGraphServer()
    private val settings = server.settings()
    private val audit = InMemoryEgressAuditLog()
    private val vault = InMemorySecretVault()

    private fun oneDrive(settings: MicrosoftSettings = this.settings) =
        OneDriveDestination(settings, vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    /** Plays the whole sign-in for OneDrive: the browser's reply goes through the same redirect the activity uses. */
    private suspend fun connectOneDrive() {
        val auth = MicrosoftAuth(MicrosoftSignIn.ONEDRIVE, settings, vault, loopbackHttp(audit))
        auth.authorizationUrl()
        val state = vault.read(MicrosoftVaultNames.PENDING_STATE)
        MicrosoftRedirect.record("${settings.redirectUri}?code=${server.expectedCode}&state=$state", vault)
        check(auth.finishConnect()) { "The sign-in should have connected" }
    }

    @Test
    fun `each destination is not offered without a client id, shows nothing and sends nothing`() = runTest {
        val unconfigured = settings.copy(clientId = "")
        val destinations = listOf(
            OneDriveDestination(unconfigured, vault, loopbackHttp(audit)),
            SharePointDestination(unconfigured, vault, loopbackHttp(audit)),
            OneNoteDestination(unconfigured, vault, loopbackHttp(audit)),
        )
        vault.write(MicrosoftSignIn.ONEDRIVE.vaultName(MicrosoftAuth.REFRESH_TOKEN), FakeGraphServer.REFRESH_TOKEN)
        val file = temp.newFile("a.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        destinations.forEach { destination ->
            assertThat(destination.isOffered()).isFalse()
            assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
            assertThat(destination.finishConnect()).isFalse()
            val result = destination.upload(UploadRequest(file, "a.pdf", "application/pdf", "h", null, null))
            assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED))
        }
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries()).isEmpty()
    }

    @Test
    fun `the three destinations are offered under their own ids, in the share sheet's order`() {
        val offered = listOf(
            OneDriveDestination(settings, vault, loopbackHttp(audit)),
            SharePointDestination(settings, vault, loopbackHttp(audit)),
            OneNoteDestination(settings, vault, loopbackHttp(audit)),
        )

        assertThat(offered.map { it.isOffered() }).containsExactly(true, true, true).inOrder()
        assertThat(offered.map { it.id }).containsExactly(
            DestinationIds.ONEDRIVE,
            DestinationIds.SHAREPOINT,
            DestinationIds.ONENOTE,
        ).inOrder()
        assertThat(offered.map { it.order }).isInOrder()
    }

    @Test
    fun `OneDrive uploads go to the app folder of the person's drive`() = runTest {
        vault.write(MicrosoftSignIn.ONEDRIVE.vaultName(MicrosoftAuth.REFRESH_TOKEN), FakeGraphServer.REFRESH_TOKEN)
        val bytes = "%PDF-1.7 scan".toByteArray()
        val file = temp.newFile("Scan.pdf").apply { writeBytes(bytes) }

        val result = oneDrive().upload(UploadRequest(file, "Scan.pdf", "application/pdf", sha256(bytes), null, null))

        val put = server.requests.single { it.method == "PUT" }
        assertThat(put.path).isEqualTo("/v1.0/me/drive/special/approot:/Scan.pdf:/content")
        assertThat(result).isEqualTo(UploadResult.Stored(server.items.single().id, bytes.size.toLong()))
    }

    @Test
    fun `a finished sign-in connects OneDrive and names the account, once`() = runTest {
        connectOneDrive()
        val destination = oneDrive()

        assertThat(destination.connection()).isEqualTo(DestinationConnection.Connected(account = "person@example.com"))
        assertThat(destination.connection()).isEqualTo(DestinationConnection.Connected(account = "person@example.com"))

        assertThat(server.requestsTo("/v1.0/me")).hasSize(1)
        assertThat(audit.entries().map { it.purpose }.toSet()).containsExactly(EgressPurpose.DESTINATION_AUTH)
    }

    @Test
    fun `OneDrive's sign-in does not connect SharePoint or OneNote`() = runTest {
        connectOneDrive()

        assertThat(SharePointDestination(settings, vault, loopbackHttp(audit)).connection())
            .isEqualTo(DestinationConnection.NotConnected)
        assertThat(OneNoteDestination(settings, vault, loopbackHttp(audit)).connection())
            .isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun `disconnecting OneDrive keeps the other two sign-ins`() = runTest {
        connectOneDrive()
        vault.write(MicrosoftSignIn.SHAREPOINT.vaultName(MicrosoftAuth.REFRESH_TOKEN), "sharepoint-token")

        oneDrive().disconnect()

        assertThat(oneDrive().connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(vault.read(MicrosoftSignIn.SHAREPOINT.vaultName(MicrosoftAuth.REFRESH_TOKEN)))
            .isEqualTo("sharepoint-token")
    }

    @Test
    fun `the scheme is msal and the client id in lower case, and the redirect is its auth path`() {
        val configured = MicrosoftSettings(clientId = "AB12-cd")

        assertThat(configured.redirectScheme).isEqualTo("msalab12-cd")
        assertThat(configured.redirectUri).isEqualTo("msalab12-cd://auth")
        assertThat(MicrosoftSettings(clientId = "  ").isConfigured).isFalse()
        assertThat(MicrosoftSettings(clientId = "").redirectScheme).isEqualTo(MicrosoftSettings.UNCONFIGURED_SCHEME)
    }

    @Test
    fun `the build's scheme agrees with the Kotlin derivation`() {
        // The root build script derives the manifest's scheme; this derives the redirect URI. They must agree, or
        // Microsoft redirects to a
        // scheme no activity declares.
        assertThat(BuildConfig.MICROSOFT_REDIRECT_SCHEME)
            .isEqualTo(MicrosoftSettings.schemeFor(BuildConfig.MICROSOFT_CLIENT_ID))
        assertThat(MicrosoftSettings.fromBuildConfig().isConfigured)
            .isEqualTo(BuildConfig.MICROSOFT_CLIENT_ID.isNotBlank())
    }

    @Test
    fun `the redirect records the reply only for a sign-in in progress`() {
        assertThat(MicrosoftRedirect.record("msalx://auth?code=c&state=s", vault)).isFalse()
        assertThat(vault.values).isEmpty()

        vault.write(MicrosoftVaultNames.PENDING_STATE, "s")
        assertThat(MicrosoftRedirect.record("msalx://auth?code=c&state=s", vault)).isTrue()

        assertThat(vault.read(MicrosoftVaultNames.PENDING_CODE)).isEqualTo("c")
        assertThat(vault.read(MicrosoftVaultNames.PENDING_RETURNED_STATE)).isEqualTo("s")
    }

    @Test
    fun `the redirect records an error from the sign-in page`() {
        vault.write(MicrosoftVaultNames.PENDING_STATE, "s")

        assertThat(MicrosoftRedirect.record("msalx://auth?error=access_denied&state=s", vault)).isTrue()

        assertThat(vault.read(MicrosoftVaultNames.PENDING_ERROR)).isEqualTo("access_denied")
    }

    @Test
    fun `the vault names of the three sign-ins are distinct`() {
        val names = listOf(MicrosoftSignIn.ONEDRIVE, MicrosoftSignIn.SHAREPOINT, MicrosoftSignIn.ONENOTE)
            .map { it.vaultName(MicrosoftAuth.REFRESH_TOKEN) }

        assertThat(names.toSet()).hasSize(3)
        assertThat(MicrosoftVaultNames.PENDING).doesNotContain(names[0])
    }
}
