// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The destination as the share sheet, the settings and the queue see it (FR-SND-009). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class DropboxDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeDropboxServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun destination(appKey: String = FakeDropboxServer.APP_KEY) =
        DropboxDestination(server.settings(appKey), vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    @Test
    fun `it is not offered without an app key`() = runTest {
        val dropbox = destination(appKey = "")

        assertThat(dropbox.isOffered()).isFalse()
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(dropbox.connectIntent(context)).isNull()
        assertThat(dropbox.finishConnect()).isFalse()
    }

    @Test
    fun `an unoffered destination never reaches the network, even with a stored token`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        val file = temp.newFile("a.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val result = destination(appKey = "").upload(UploadRequest(file, "a.pdf", "application/pdf", "h"))

        assertThat(result).isEqualTo(UploadResult.Failed(DropboxReasons.CLIENT_REFUSED))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries()).isEmpty()
    }

    @Test
    fun `it is offered with an app key, under the dropbox id`() {
        val dropbox = destination()

        assertThat(dropbox.isOffered()).isTrue()
        assertThat(dropbox.id).isEqualTo(DestinationIds.DROPBOX)
        assertThat(dropbox.order).isGreaterThan(0)
    }

    @Test
    fun `the build's own settings decide whether it is offered`() {
        val fromBuild = DropboxDestination(vault, loopbackHttp(audit))

        assertThat(fromBuild.isOffered()).isEqualTo(BuildConfig.DROPBOX_APP_KEY.isNotBlank())
    }

    @Test
    fun `the label comes from the module's strings`() {
        assertThat(destination().label(context)).isEqualTo(context.getString(R.string.os_destinations_dropbox_label))
        assertThat(destination().label(context)).isEqualTo("Dropbox")
    }

    @Test
    fun `the connect intent opens the consent page in a browser`() {
        val intent = destination().connectIntent(context)!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.categories).contains(Intent.CATEGORY_BROWSABLE)
        assertThat(intent.dataString).startsWith("${server.base}/auth?")
        assertThat(intent.data!!.getQueryParameter("state")).isEqualTo(vault.read(DropboxVaultNames.PENDING_STATE))
        assertThat(intent.data!!.getQueryParameter("token_access_type")).isEqualTo("offline")
    }

    @Test
    fun `connection follows what the vault holds`() = runTest {
        val dropbox = destination()
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.NotConnected)

        vault.write(DropboxVaultNames.SIGN_IN_AGAIN, "1")
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.SignInAgain)

        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `a whole sign-in connects the destination and reads the account name once`() = runTest {
        val dropbox = destination()
        val state = UrlCodec.queryOf(dropbox.authorizationUrl())["state"]
        DropboxRedirect.record(
            "db-${FakeDropboxServer.APP_KEY}://auth?code=${server.expectedCode}&state=$state",
            vault,
        )

        assertThat(dropbox.finishConnect()).isTrue()

        assertThat(server.requestsTo("/2/users/get_current_account")).hasSize(1)
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.Connected("Ada Lovelace"))
    }

    @Test
    fun `disconnect deletes the tokens and the account name`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        vault.write(DropboxVaultNames.ACCOUNT, "Ada Lovelace")
        vault.write(DropboxVaultNames.SIGN_IN_AGAIN, "1")
        val dropbox = destination()

        dropbox.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(dropbox.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun `an upload goes to the app folder with the connected sign-in`() = runTest {
        vault.write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
        val bytes = "%PDF-1.7 scan".toByteArray()
        val file = temp.newFile("scan.pdf").apply { writeBytes(bytes) }

        val result = destination().upload(
            UploadRequest(file, "Scan.pdf", "application/pdf", sha256(bytes), subfolder = "Receipts"),
        )

        val stored = server.files.getValue("/Receipts/Scan.pdf")
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, bytes.size.toLong()))
        assertThat(audit.entries().map { it.purpose }.toSet())
            .containsExactly(EgressPurpose.DESTINATION_AUTH, EgressPurpose.DESTINATION_UPLOAD)
    }
}
