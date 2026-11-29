// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.net.toUri
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * OneDrive as a destination (FR-SND-009): files go into the app's own folder, `Apps/OpenScanner` in the person's
 * OneDrive, through
 * Microsoft Graph with the `Files.ReadWrite.AppFolder` scope. The app sees nothing else in the drive.
 *
 * It is offered only in a build made with a Microsoft application id ([isOffered] is false otherwise), so nothing in
 * the UI shows it.
 * The sign-in is separate from SharePoint's and OneNote's, so a personal account needs no administrator consent.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class OneDriveDestination internal constructor(
    private val settings: MicrosoftSettings,
    private val account: MicrosoftAccount,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(MicrosoftSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: MicrosoftSettings, vault: SecretVault, http: EgressHttp) : this(
        settings,
        MicrosoftAccount(MicrosoftSignIn.ONEDRIVE, settings, vault, http),
    )

    override val id: String = DestinationIds.ONEDRIVE

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_microsoft_onedrive_label)

    override fun isOffered(): Boolean = settings.isConfigured

    override suspend fun connection(): DestinationConnection =
        if (isOffered()) account.connection() else DestinationConnection.NotConnected

    /** The sign-in page, for the browser. Starting a new sign-in replaces any unfinished one. */
    override fun connectIntent(context: Context): Intent? {
        if (!isOffered()) return null
        return Intent(Intent.ACTION_VIEW, account.auth.authorizationUrl().toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
    }

    override suspend fun finishConnect(): Boolean = isOffered() && account.auth.finishConnect()

    override suspend fun disconnect() = account.auth.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED)
        return account.files.upload(request, MicrosoftLocation(drivePath = APP_FOLDER_DRIVE, rootFolder = null))
    }

    internal companion object {
        /** After Drive (30), which it sits beside in the share sheet. */
        const val ORDER = 31

        /** The app folder's drive path: the person's own drive, its special `approot` folder. */
        const val APP_FOLDER_DRIVE = "/me/drive/special/approot"
    }
}
