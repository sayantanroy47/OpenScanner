// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A SharePoint library as a destination: the chosen library receives the file, and the picker lists what the person can
 * choose (FR-SND-009).
 */
class SharePointDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeGraphServer()
    private val settings = server.settings()
    private val audit = InMemoryEgressAuditLog()
    private val vault = InMemorySecretVault().apply {
        write(MicrosoftSignIn.SHAREPOINT.vaultName(MicrosoftAuth.REFRESH_TOKEN), FakeGraphServer.REFRESH_TOKEN)
    }

    private fun destination(settings: MicrosoftSettings = this.settings) =
        SharePointDestination(settings, vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    private fun request(bytes: ByteArray = "%PDF-1.7 scan".toByteArray()): UploadRequest {
        val file = temp.newFile("Receipt.pdf").apply { writeBytes(bytes) }
        return UploadRequest(file, "Receipt.pdf", "application/pdf", sha256(bytes), null, "Receipts")
    }

    @Test
    fun `without a chosen library nothing is sent and the upload says so`() = runTest {
        val result = destination().upload(request())

        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.SHAREPOINT_NO_LIBRARY))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `the chosen library receives the file under OpenScanner, in the subfolder`() = runTest {
        MicrosoftChoices(vault)
            .chooseSharePointLibrary(MicrosoftPick(id = "drive-1", name = "Contoso Team · Documents"))
        val bytes = "%PDF-1.7 scan".toByteArray()

        val result = destination().upload(request(bytes))

        val put = server.requests.single { it.method == "PUT" }
        assertThat(put.path).isEqualTo("/v1.0/drives/drive-1/root:/OpenScanner/Receipts/Receipt.pdf:/content")
        assertThat(put.headers["authorization"]).isEqualTo("Bearer access-1")
        val stored = server.item("drive-1", "OpenScanner/Receipts/Receipt.pdf")
        assertThat(stored).isNotNull()
        assertThat(result).isEqualTo(UploadResult.Stored(stored!!.id, bytes.size.toLong()))
    }

    @Test
    fun `the chosen library and its name are kept between runs`() {
        MicrosoftChoices(vault).chooseSharePointLibrary(MicrosoftPick(id = "drive-2", name = "Contoso Team · Receipts"))

        assertThat(MicrosoftChoices(vault).sharePointLibrary())
            .isEqualTo(MicrosoftPick(id = "drive-2", name = "Contoso Team · Receipts"))
    }

    @Test
    fun `the picker lists the sites a search finds and the libraries of a site`() = runTest {
        val browser = MicrosoftAccount(MicrosoftSignIn.SHAREPOINT, settings, vault, loopbackHttp(audit)).browser

        val sites = browser.sites("Contoso") as Browse.Items<MicrosoftPick>
        val libraries = browser.libraries("site-1") as Browse.Items<MicrosoftPick>
        val empty = browser.libraries("site-2") as Browse.Items<MicrosoftPick>

        assertThat(sites.items).containsExactly(
            MicrosoftPick("site-1", "Contoso Team"),
            MicrosoftPick("site-2", "Empty Site"),
        ).inOrder()
        assertThat(libraries.items).containsExactly(
            MicrosoftPick("drive-1", "Documents"),
            MicrosoftPick("drive-2", "Receipts"),
        ).inOrder()
        assertThat(empty.items).isEmpty()
        assertThat(server.requestsTo("/v1.0/sites")).hasSize(1)
    }

    @Test
    fun `a picker with no sign-in left is told to sign in again`() = runTest {
        val empty = InMemorySecretVault()

        val account = MicrosoftAccount(MicrosoftSignIn.SHAREPOINT, settings, empty, loopbackHttp(audit))
        val listing = account.browser.sites("x")

        assertThat(listing).isInstanceOf(Browse.Stopped::class.java)
        assertThat((listing as Browse.Stopped).result).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `it is not offered without a client id, and sends nothing`() = runTest {
        val unconfigured = destination(settings.copy(clientId = ""))

        assertThat(unconfigured.isOffered()).isFalse()
        assertThat(unconfigured.upload(request())).isEqualTo(UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries()).isEmpty()
    }

    @Test
    fun `it is offered under the sharepoint id, after OneDrive`() {
        assertThat(destination().isOffered()).isTrue()
        assertThat(destination().id).isEqualTo("sharepoint")
        assertThat(destination().order).isGreaterThan(OneDriveDestination.ORDER)
    }
}
