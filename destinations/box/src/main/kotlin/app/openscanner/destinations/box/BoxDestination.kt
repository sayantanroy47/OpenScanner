// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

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
 * Box as a destination (FR-SND-009): files go into `OpenScanner/<subfolder>` in the person's Box, found or created by name.
 *
 * The sign-in is the OAuth authorization-code flow with PKCE in the person's browser ([BoxAuth]), with the client secret Box's token
 * endpoint requires; the uploads are plain HTTP calls ([BoxClient]). A build made without both a client id and a client secret does
 * not offer Box at all ([isOffered] is false), so nothing in the UI shows it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class BoxDestination internal constructor(
    private val settings: BoxSettings,
    private val auth: BoxAuth,
    private val client: BoxClient,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(BoxSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: BoxSettings, vault: SecretVault, http: EgressHttp) : this(
        settings = settings,
        auth = BoxAuth(settings, vault, http),
        http = http,
    )

    private constructor(settings: BoxSettings, auth: BoxAuth, http: EgressHttp) : this(
        settings = settings,
        auth = auth,
        client = BoxClient(http, auth, apiBase = settings.apiBase, uploadBase = settings.uploadBase),
    )

    override val id: String = DestinationIds.BOX

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_box_label)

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

    /** Exchanges the code, then reads the account's name once so the connection can show it without a request. */
    override suspend fun finishConnect(): Boolean {
        if (!isOffered() || !auth.finishConnect()) return false
        client.accountName()?.let { auth.rememberAccount(it) }
        return true
    }

    override suspend fun disconnect() = auth.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(BoxReasons.CLIENT_REFUSED)
        return client.upload(request)
    }

    private companion object {
        /** After Dropbox, which is listed after Google Drive. */
        const val ORDER = 50
    }
}
