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
 * OneNote as a destination (FR-SND-014): each file becomes a page in the section the person chose, or in the
 * OpenScanner notebook's
 * Scans section when none is chosen, through Microsoft Graph with `Notes.Create` and `Notes.ReadWrite`.
 *
 * A page is not a file, so the destination does not sync or replace one: a retry of the same file is recognised by its
 * title in the
 * section (see [MicrosoftOneNote]). A file over OneNote's 25 MB part limit is refused rather than sent.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class OneNoteDestination internal constructor(
    private val settings: MicrosoftSettings,
    internal val account: MicrosoftAccount,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp) : this(MicrosoftSettings.fromBuildConfig(), vault, http)

    internal constructor(settings: MicrosoftSettings, vault: SecretVault, http: EgressHttp) : this(
        settings,
        MicrosoftAccount(MicrosoftSignIn.ONENOTE, settings, vault, http),
    )

    override val id: String = DestinationIds.ONENOTE

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_microsoft_onenote_label)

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
        return account.oneNote.upload(request)
    }

    internal companion object {
        /** After SharePoint. */
        const val ORDER = 33
    }
}
