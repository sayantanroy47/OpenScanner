// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.security.InMemoryEgressAuditLog
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The intent the Drive row starts, and the name it shows: the two Android-facing parts of the destination. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class DriveConnectIntentTest {
    private val server = FakeDriveServer()
    private val vault = InMemorySecretVault()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun destination(clientId: String = FakeDriveServer.CLIENT_ID) =
        DriveDestination(server.settings(clientId), vault, loopbackHttp(InMemoryEgressAuditLog()))

    @After
    fun stop() = server.close()

    @Test
    fun `the connect intent opens the consent page in a browser`() {
        val intent = destination().connectIntent(context)!!

        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.categories).contains(Intent.CATEGORY_BROWSABLE)
        assertThat(intent.dataString).startsWith("${server.base}/auth?")
        assertThat(intent.data!!.getQueryParameter("state")).isEqualTo(vault.read(DriveVaultNames.PENDING_STATE))
        assertThat(intent.data!!.getQueryParameter("code_challenge"))
            .isEqualTo(PkceChallenge.challengeFor(vault.read(DriveVaultNames.PENDING_VERIFIER)!!))
    }

    @Test
    fun `there is no connect intent without a client id`() {
        assertThat(destination(clientId = "").connectIntent(context)).isNull()
        assertThat(vault.values).isEmpty()
    }

    @Test
    fun `the label comes from the module's strings`() {
        assertThat(destination().label(context)).isEqualTo(context.getString(R.string.os_destinations_drive_label))
        assertThat(destination().label(context)).isEqualTo("Google Drive")
    }
}
