// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.net.toUri
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The folder the person chose, as a destination (FR-SND-003).
 *
 * Auto-export and inbox mode both send to this destination, and so does "Save to folder" on the share sheet. The folder is the
 * tree URI in [SendToSettings.defaultFolderUri]; without one the destination is still offered, and an upload reports that no
 * folder has been chosen, so the Sending list can say what to do.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class FolderDestination(
    private val context: Context,
    private val settings: TypedSettingsStore<SendToSettings>,
) : UploadDestination {
    private val uploader = FolderUploader(
        folderUri = { settings.get().defaultFolderUri },
        storeFor = { uri -> SafFolderStore(context.contentResolver, uri.toUri()) },
    )

    override val id: String = DestinationIds.FOLDER

    /** First in the share sheet: a folder on the phone needs no account and no network. */
    override val order: Int = 10

    override val icon: ImageVector get() = OsIcons.Download

    override fun label(context: Context): String = context.getString(R.string.os_destinations_folder_label)

    override suspend fun upload(request: UploadRequest): UploadResult = uploader.upload(request)
}
