// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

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

/** The destination as the share sheet, the settings and the queue see it (FR-SND-006). */
class DriveDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeDriveServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()

    private fun destination(clientId: String = FakeDriveServer.CLIENT_ID) =
        DriveDestination(server.settings(clientId), vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    @Test
    fun `it is not offered without a client id`() = runTest {
        val drive = destination(clientId = "")

        assertThat(drive.isOffered()).isFalse()
        assertThat(drive.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(drive.finishConnect()).isFalse()
    }

    @Test
    fun `an unoffered destination never reaches the network, even with a stored token`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        val file = temp.newFile("a.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val result = destination(clientId = "").upload(UploadRequest(file, "a.pdf", "application/pdf", "h", null, null))

        assertThat(result).isInstanceOf(UploadResult.Failed::class.java)
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries()).isEmpty()
    }

    @Test
    fun `it is offered with a client id, under the drive id`() {
        val drive = destination()

        assertThat(drive.isOffered()).isTrue()
        assertThat(drive.id).isEqualTo(DestinationIds.DRIVE)
        assertThat(drive.order).isGreaterThan(0)
    }

    @Test
    fun `the build's own settings decide whether it is offered`() {
        val fromBuild = DriveDestination(vault, loopbackHttp(audit))

        assertThat(fromBuild.isOffered()).isEqualTo(BuildConfig.DRIVE_CLIENT_ID.isNotBlank())
    }

    @Test
    fun `connection follows what the vault holds`() = runTest {
        val drive = destination()
        assertThat(drive.connection()).isEqualTo(DestinationConnection.NotConnected)

        vault.write(DriveVaultNames.SIGN_IN_AGAIN, "1")
        assertThat(drive.connection()).isEqualTo(DestinationConnection.SignInAgain)

        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        assertThat(drive.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `a whole sign-in connects the destination`() = runTest {
        val drive = destination()
        val state = UrlCodec.queryOf(drive.authorizationUrl())["state"]
        DriveRedirect.record("${server.settings().redirectUri}?code=${server.expectedCode}&state=$state", vault)

        assertThat(drive.finishConnect()).isTrue()
        assertThat(drive.connection()).isEqualTo(DestinationConnection.Connected(null))
    }

    @Test
    fun `disconnect deletes the tokens`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        vault.write(DriveVaultNames.SIGN_IN_AGAIN, "1")
        val drive = destination()

        drive.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(drive.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(audit.entries().single().purpose).isEqualTo(EgressPurpose.DESTINATION_AUTH)
    }

    @Test
    fun `an upload goes to the OpenScanner folder`() = runTest {
        vault.write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
        val bytes = "%PDF-1.7 scan".toByteArray()
        val file = temp.newFile("scan.pdf").apply { writeBytes(bytes) }

        val result = destination().upload(UploadRequest(file, "Scan.pdf", "application/pdf", sha256(bytes), null, null))

        val stored = server.uploadedFiles().single()
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, bytes.size.toLong()))
        assertThat(stored.parents).containsExactly(server.folder("OpenScanner")!!.id)
    }
}
