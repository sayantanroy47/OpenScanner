// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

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
 * Dropbox as a destination (FR-SND-009): files go into the person's app folder, `/<subfolder>/<name>`, so the app sees only what it
 * wrote there.
 *
 * The sign-in is the OAuth authorization-code flow with PKCE in the person's browser ([DropboxAuth]), and the uploads are plain HTTP
 * calls ([DropboxClient]); neither needs a Dropbox SDK. A build made without an app key does not offer Dropbox at all
 * ([isOffered] is false), so nothing in the UI shows it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class DropboxDestination internal constructor(
    private val settings: DropboxSettings,
    private val auth: DropboxAuth,
    private val client: DropboxClient,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(DropboxSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: DropboxSettings, vault: SecretVault, http: EgressHttp) : this(
        settings = settings,
        auth = DropboxAuth(settings, vault, http),
        http = http,
    )

    private constructor(settings: DropboxSettings, auth: DropboxAuth, http: EgressHttp) : this(
        settings = settings,
        auth = auth,
        client = DropboxClient(http, auth, rpcBase = settings.rpcBase, contentBase = settings.contentBase),
    )

    override val id: String = DestinationIds.DROPBOX

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_dropbox_label)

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

    /** Exchanges the code, then reads the account's name once so the Sending list can show it. */
    override suspend fun finishConnect(): Boolean {
        if (!isOffered() || !auth.finishConnect()) return false
        client.accountName()?.let(auth::rememberAccount)
        return true
    }

    override suspend fun disconnect() = auth.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(DropboxReasons.CLIENT_REFUSED)
        return client.upload(request)
    }

    private companion object {
        /** After Google Drive, which the share sheet lists first among the clouds. */
        const val ORDER = 40
    }
}
