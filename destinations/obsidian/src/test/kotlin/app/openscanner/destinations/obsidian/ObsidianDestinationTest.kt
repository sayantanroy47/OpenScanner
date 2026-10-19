// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap

class ObsidianDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val values = ConcurrentHashMap<String, String>()
    private val vault = object : SecretVault {
        override fun read(name: String): String? = values[name]

        override fun write(name: String, value: String) {
            values[name] = value
        }

        override fun delete(name: String) {
            values.remove(name)
        }
    }

    private val store = MemoryObsidianStore()
    private val documents = object : ObsidianDocuments {
        override suspend fun read(documentId: String?): ObsidianDocument? = null
    }
    private val destination = ObsidianDestination(vault, documents) { store }

    private fun request(): UploadRequest {
        val file = temp.newFile("scan.pdf").apply { writeBytes(ByteArray(16)) }
        return UploadRequest(
            file = file,
            displayName = "Receipt.pdf",
            mimeType = "application/pdf",
            contentHash = sha256Hex(file.readBytes()),
            resumeToken = null,
            subfolder = null,
        )
    }

    @Test
    fun aSendWithNoFolderChosenSaysSo() = runTest {
        assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(destination.upload(request())).isEqualTo(UploadResult.Failed(ReasonKeys.FOLDER_NOT_CHOSEN))
    }

    @Test
    fun aChosenVaultIsConnectedByItsNameAndWritesTheNote() = runTest {
        vault.write(ObsidianVaultNames.FOLDER_URI, "content://tree/primary%3ANotes")
        vault.write(ObsidianVaultNames.VAULT_NAME, "Notes")

        assertThat(destination.connection()).isEqualTo(DestinationConnection.Connected("Notes"))
        val result = destination.upload(request())

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Receipt.md", remoteSize = 16L))
        assertThat(store.paths()).containsExactly("OpenScanner/Receipt.md", "OpenScanner/attachments/Receipt.pdf").inOrder()
    }

    @Test
    fun disconnectForgetsTheVault() = runTest {
        vault.write(ObsidianVaultNames.FOLDER_URI, "content://tree/x")
        vault.write(ObsidianVaultNames.VAULT_NAME, "Notes")

        destination.disconnect()

        assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
        assertThat(values).isEmpty()
    }
}
