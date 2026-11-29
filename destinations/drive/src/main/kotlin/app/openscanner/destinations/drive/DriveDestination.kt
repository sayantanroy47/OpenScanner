// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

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
 * Google Drive as a destination (FR-SND-006): uploads into `/OpenScanner/<subfolder>` with the `drive.file` scope, so
 * the app sees only the files it made.
 *
 * It works the same in both flavours. The sign-in is the OAuth authorization-code flow with PKCE in the person's
 * browser ([DriveAuth]), and the uploads are plain REST calls ([DriveClient]); neither needs Play services.
 *
 * A build made without a client id does not offer Drive at all ([isOffered] is false), so nothing in the UI shows it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class DriveDestination internal constructor(
    private val settings: DriveSettings,
    private val auth: DriveAuth,
    private val client: DriveClient,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(DriveSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: DriveSettings, vault: SecretVault, http: EgressHttp) : this(
        settings = settings,
        auth = DriveAuth(settings, vault, http),
        http = http,
    )

    private constructor(settings: DriveSettings, auth: DriveAuth, http: EgressHttp) : this(
        settings = settings,
        auth = auth,
        client = DriveClient(http, auth, apiBase = settings.apiBase, uploadBase = settings.uploadBase),
    )

    override val id: String = DestinationIds.DRIVE

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_drive_label)

    override fun isOffered(): Boolean = settings.isConfigured

    override suspend fun connection(): DestinationConnection =
        if (isOffered()) auth.connection() else DestinationConnection.NotConnected

    /** The consent page, for the browser. Starting a new sign-in replaces any unfinished one. */
    override fun connectIntent(context: Context): Intent? {
        if (!isOffered()) return null
        return Intent(Intent.ACTION_VIEW, authorizationUrl().toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
    }

    /** The consent page's address, with a new PKCE challenge and state kept in the vault. */
    internal fun authorizationUrl(): String = auth.authorizationUrl()

    override suspend fun finishConnect(): Boolean = isOffered() && auth.finishConnect()

    override suspend fun disconnect() = auth.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(DriveReasons.CLIENT_REFUSED)
        return client.upload(request)
    }

    /**
     * Writes a file a destination made for the upload: a Google Doc or Sheet ([DriveUpload.convertTo]). It shares this sign-in and
     * the same client, so the folder cache and the token are the Drive destination's own (FR-SND-014).
     */
    internal suspend fun store(upload: DriveUpload): UploadResult {
        if (!isOffered()) return UploadResult.Failed(DriveReasons.CLIENT_REFUSED)
        return client.store(upload, resumeToken = null)
    }

    private companion object {
        /** After a folder on the device and email, which need no account. */
        const val ORDER = 30
    }
}
