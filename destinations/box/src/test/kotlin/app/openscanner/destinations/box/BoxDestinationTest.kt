// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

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

/** The destination as the share sheet, the settings and the queue see it, and the intent its row starts (FR-SND-009). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class BoxDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeBoxServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun destination(clientId: String = FakeBoxServer.CLIENT_ID, clientSecret: String = FakeBoxServer.CLIENT_SECRET) =
        BoxDestination(server.settings(clientId, clientSecret), vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    @Test
    fun `it is not offered without a client id, and not offered without a client secret either`() = runTest {
        for (box in listOf(destination(clientId = ""), destination(clientSecret = ""))) {
            assertThat(box.isOffered()).isFalse()
            assertThat(box.connection()).isEqualTo(DestinationConnection.NotConnected)
            assertThat(box.connectIntent(context)).isNull()
            assertThat(box.finishConnect()).isFalse()
        }
    }

    @Test
    fun `an unoffered destination never reaches the network, even with a stored token`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val file = temp.newFile("a.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val result = destination(clientSecret = "").upload(UploadRequest(file, "a.pdf", "application/pdf", "h"))

        assertThat(result).isEqualTo(UploadResult.Failed(BoxReasons.CLIENT_REFUSED))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries()).isEmpty()
    }

    @Test
    fun `it is offered with both values, under the box id`() {
        val box = destination()

        assertThat(box.isOffered()).isTrue()
        assertThat(box.id).isEqualTo(DestinationIds.BOX)
        assertThat(box.order).isGreaterThan(0)
    }

    @Test
    fun `the build's own settings decide whether it is offered`() {
        val fromBuild = BoxDestination(vault, loopbackHttp(audit))

        assertThat(fromBuild.isOffered())
            .isEqualTo(BuildConfig.BOX_CLIENT_ID.isNotBlank() && BuildConfig.BOX_CLIENT_SECRET.isNotBlank())
    }

    @Test
    fun `the label comes from the module's strings`() {
        assertThat(destination().label(context)).isEqualTo(context.getString(R.string.os_destinations_box_label))
        assertThat(destination().label(context)).isEqualTo("Box")
    }

    @Test
    fun `the connect intent opens the consent page in a browser, without the secret`() {
        val intent = destination().connectIntent(context)!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.categories).contains(Intent.CATEGORY_BROWSABLE)
        assertThat(intent.dataString).startsWith("${server.base}/auth?")
        assertThat(intent.data!!.getQueryParameter("state")).isEqualTo(vault.read(BoxVaultNames.PENDING_STATE))
        assertThat(intent.data!!.getQueryParameter("client_secret")).isNull()
    }

    @Test
    fun `a whole sign-in connects the destination and reads the account name once`() = runTest {
        val box = destination()
        val state = UrlCodec.queryOf(box.authorizationUrl())["state"]
        BoxRedirect.record(
            "boxsdk-${FakeBoxServer.CLIENT_ID}://auth?code=${server.expectedCode}&state=$state",
            vault,
        )

        assertThat(box.finishConnect()).isTrue()

        assertThat(server.requestsTo("/2.0/users/me")).hasSize(1)
        assertThat(box.connection()).isEqualTo(DestinationConnection.Connected("Ada Lovelace"))
    }

    @Test
    fun `disconnect deletes the tokens and the account name`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        vault.write(BoxVaultNames.ACCOUNT, "Ada Lovelace")
        val box = destination()

        box.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(box.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun `an upload goes to the OpenScanner folder with the connected sign-in`() = runTest {
        vault.write(BoxVaultNames.REFRESH_TOKEN, FakeBoxServer.REFRESH_TOKEN)
        val bytes = "%PDF-1.7 scan".toByteArray()
        val file = temp.newFile("scan.pdf").apply { writeBytes(bytes) }

        val result = destination().upload(
            UploadRequest(file, "Scan.pdf", "application/pdf", sha256(bytes), subfolder = "Receipts"),
        )

        val folder = server.folder("OpenScanner")!!
        val receipts = server.folder("Receipts", folder.id)!!
        val stored = server.files().single()
        assertThat(stored.parent).isEqualTo(receipts.id)
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, bytes.size.toLong()))
        assertThat(audit.entries().map { it.purpose }.toSet())
            .containsExactly(EgressPurpose.DESTINATION_AUTH, EgressPurpose.DESTINATION_UPLOAD)
    }
}
