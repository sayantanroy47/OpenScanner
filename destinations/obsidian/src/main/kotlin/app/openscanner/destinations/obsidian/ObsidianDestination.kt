// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.net.toUri
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** The names this destination keeps in the [SecretVault]: the vault folder's tree URI and the vault's name in Obsidian. */
internal object ObsidianVaultNames {
    const val FOLDER_URI = "obsidian.folder_uri"
    const val VAULT_NAME = "obsidian.vault_name"
}

/** Releases the persisted read and write grant the picker gave the app on [uri]; a grant that is already gone is not an error. */
internal fun releaseFolderGrant(context: Context, uri: String) {
    runCatching {
        context.contentResolver.releasePersistableUriPermission(
            uri.toUri(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }
}

/**
 * Obsidian or Logseq as a destination (FR-SND-015): a note and its file, written into a vault folder the person chose.
 *
 * It is a folder on the device with a Markdown note beside each file, so it needs no account and no network, and is offered in every
 * build. The folder is picked on the setup screen, which persists the grant; a send then writes through the Storage Access Framework
 * (see [ObsidianWriter]). The send's result id is the note's path in the vault, which "Open in Obsidian" ([ObsidianOpen]) uses.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class ObsidianDestination internal constructor(
    private val vault: SecretVault,
    private val documents: ObsidianDocuments,
    /** Gives back the read and write grant the app holds on a vault folder, when the vault is forgotten. */
    private val releaseGrant: (String) -> Unit = {},
    private val storeFor: (String) -> ObsidianStore,
) : UploadDestination {
    @Inject
    constructor(context: Context, vault: SecretVault, documents: ObsidianSource) : this(
        vault = vault,
        documents = documents,
        releaseGrant = { uri -> releaseFolderGrant(context, uri) },
        storeFor = { uri -> SafObsidianStore(context.contentResolver, uri.toUri()) },
    )

    override val id: String = DestinationIds.OBSIDIAN

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Folder

    override fun label(context: Context): String = context.getString(R.string.os_destinations_obsidian_label)

    /** Always offered: a folder on the device needs no account, and nothing leaves the phone. */
    override fun isOffered(): Boolean = true

    override suspend fun connection(): DestinationConnection {
        if (vault.read(ObsidianVaultNames.FOLDER_URI) == null) return DestinationConnection.NotConnected
        return DestinationConnection.Connected(vault.read(ObsidianVaultNames.VAULT_NAME))
    }

    /** The setup screen, which picks the folder. It is started by the destinations settings. */
    override fun connectIntent(context: Context): Intent = Intent(context, ObsidianSetupActivity::class.java)

    /**
     * Forgets the vault and gives its folder's grant back. A persisted grant never lapses on its own, and each pick adds one more against
     * the app's limit, so the app keeps no access to a folder it no longer uses.
     */
    override suspend fun disconnect() {
        vault.read(ObsidianVaultNames.FOLDER_URI)?.let(releaseGrant)
        vault.delete(ObsidianVaultNames.FOLDER_URI)
        vault.delete(ObsidianVaultNames.VAULT_NAME)
    }

    override suspend fun upload(request: UploadRequest): UploadResult {
        val uri = vault.read(ObsidianVaultNames.FOLDER_URI) ?: return UploadResult.Failed(ReasonKeys.FOLDER_NOT_CHOSEN)
        return try {
            val document = documents.read(request.documentId)
            ObsidianWriter.write(storeFor(uri), request, document)
        } catch (permission: SecurityException) {
            UploadResult.Failed(ReasonKeys.FOLDER_PERMISSION_LOST)
        }
    }

    private companion object {
        /** After the folder on the device, as the share sheet lists the destinations that need no account. */
        const val ORDER = 35
    }
}
