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
 * A SharePoint document library as a destination (FR-SND-009): files go into `OpenScanner/<subfolder>` in the library
 * the person
 * chose in the library picker, through Microsoft Graph with `Sites.ReadWrite.All`.
 *
 * Nothing is sent until a library is chosen: an upload with none returns [MicrosoftReasons.SHAREPOINT_NO_LIBRARY],
 * which the Sending
 * list tells the person to fix in Settings. The choice is kept by [MicrosoftChoices].
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class SharePointDestination internal constructor(
    private val settings: MicrosoftSettings,
    internal val account: MicrosoftAccount,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(MicrosoftSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: MicrosoftSettings, vault: SecretVault, http: EgressHttp) : this(
        settings,
        MicrosoftAccount(MicrosoftSignIn.SHAREPOINT, settings, vault, http),
    )

    override val id: String = DestinationIds.SHAREPOINT

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String =
        context.getString(R.string.os_destinations_microsoft_sharepoint_label)

    override fun isOffered(): Boolean = settings.isConfigured

    override suspend fun connection(): DestinationConnection =
        if (isOffered()) account.connection() else DestinationConnection.NotConnected

    override fun connectIntent(context: Context): Intent? {
        if (!isOffered()) return null
        return Intent(Intent.ACTION_VIEW, account.auth.authorizationUrl().toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
    }

    override suspend fun finishConnect(): Boolean = isOffered() && account.auth.finishConnect()

    override suspend fun disconnect() = account.auth.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED)
        val library = account.choices.sharePointLibrary()
            ?: return UploadResult.Failed(MicrosoftReasons.SHAREPOINT_NO_LIBRARY)
        return account.files.upload(
            request,
            MicrosoftLocation(drivePath = "/drives/${UrlCodec.encode(library.id)}/root", rootFolder = ROOT_FOLDER),
        )
    }

    internal companion object {
        /** After OneDrive. */
        const val ORDER = 32

        /** The folder under the library every upload goes into, as Drive's is `OpenScanner`. */
        const val ROOT_FOLDER = "OpenScanner"
    }
}
