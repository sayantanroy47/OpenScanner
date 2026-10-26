// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.HttpReply
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.JsonObject

/**
 * Notion as a destination (FR-SND-014): each document becomes a page under a parent page the person chose.
 *
 * The person pastes an internal-integration token and the parent page. The token goes in the [SecretVault]; the page is checked
 * with Notion before anything is kept ([finishConnect], when the app is back in front of the person). A send uploads the file,
 * then creates the page with the file, a line of facts (type, pages, tags) and the recognised text. A send whose page a previous
 * attempt already made is reported as stored, not made again.
 *
 * Notion needs no client registration, so the destination is always offered. What it needs is the person's own setup.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class NotionDestination internal constructor(
    private val vault: SecretVault,
    private val client: NotionClient,
    private val documents: NotionDocuments,
    private val now: () -> Long,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp, documents: NotionSource) : this(
        vault = vault,
        client = NotionClient(http),
        documents = documents,
        now = System::currentTimeMillis,
    )

    private val files = NotionFiles(client)
    private val pages = NotionPages(client, now)

    override val id: String = DestinationIds.NOTION

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_notion_label)

    /** Always offered: the setup is the person's own, and nothing in the build is needed. */
    override fun isOffered(): Boolean = true

    override suspend fun connection(): DestinationConnection = when {
        vault.read(NotionVaultNames.TOKEN) == null -> DestinationConnection.NotConnected
        vault.read(NotionVaultNames.SIGN_IN_AGAIN) != null -> DestinationConnection.SignInAgain
        else -> DestinationConnection.Connected(vault.read(NotionVaultNames.ACCOUNT))
    }

    /** The setup screen. It keeps what the person entered and returns; the check runs in [finishConnect]. */
    override fun connectIntent(context: Context): Intent = Intent(context, NotionSetupActivity::class.java)

    /** Checks a setup the person just entered. Returns true when the connection is kept. */
    override suspend fun finishConnect(): Boolean {
        val token = vault.read(NotionVaultNames.PENDING_TOKEN) ?: return false
        val page = vault.read(NotionVaultNames.PENDING_PAGE)
        if (page == null) {
            NotionVault.clearPending(vault)
            return false
        }
        return when (val checked = verify(token, page)) {
            is Outcome.Value -> {
                NotionVault.clearPending(vault)
                vault.write(NotionVaultNames.TOKEN, token)
                vault.write(NotionVaultNames.PAGE, page)
                vault.write(NotionVaultNames.BOT_ID, checked.value.botId)
                val account = checked.value.account
                if (account != null) vault.write(NotionVaultNames.ACCOUNT, account) else vault.delete(NotionVaultNames.ACCOUNT)
                vault.delete(NotionVaultNames.SIGN_IN_AGAIN)
                vault.delete(NotionVaultNames.LAST_ERROR)
                true
            }

            is Outcome.Stop -> {
                // A check that could not reach Notion keeps the token the person pasted, so they do not have to find and paste it again.
                // Only an answer clears it: a refused token, or a setup the check cannot use.
                if (checked.result !is UploadResult.Retry) NotionVault.clearPending(vault)
                vault.write(NotionVaultNames.LAST_ERROR, reasonOf(checked.result))
                false
            }
        }
    }

    override suspend fun connectProblem(): Int? =
        if (vault.read(NotionVaultNames.TOKEN) == null) notionErrorText(vault.read(NotionVaultNames.LAST_ERROR)) else null

    override suspend fun disconnect() = NotionVault.forget(vault)

    override suspend fun upload(request: UploadRequest): UploadResult {
        val outcome = send(request)
        // A refused token is remembered until the person connects again, so the Settings row can say so.
        if (outcome is UploadResult.NeedsSignIn) vault.write(NotionVaultNames.SIGN_IN_AGAIN, "1")
        return outcome
    }

    private suspend fun send(request: UploadRequest): UploadResult {
        if (!request.file.isFile) return UploadResult.Failed(NotionReasons.FILE_MISSING)
        val token = vault.read(NotionVaultNames.TOKEN) ?: return UploadResult.NeedsSignIn
        val parent = vault.read(NotionVaultNames.PAGE) ?: return UploadResult.Failed(NotionReasons.NOT_CHOSEN)
        val botId = vault.read(NotionVaultNames.BOT_ID) ?: return UploadResult.NeedsSignIn
        val title = NotionBlocks.titleOf(request.displayName)

        // A page this integration made under the same title in the last days, whose content carries this file's reference, is the send a
        // previous attempt already finished. A same-titled page with other content is another document. Under Skip, the title alone decides.
        val reference = if (request.conflict == ConflictPolicy.SKIP) null else NotionBlocks.referenceOf(request.contentHash)
        val existing = when (val found = pages.recent(token, parent, title, botId, reference)) {
            is Outcome.Stop -> return found.result
            is Outcome.Value -> found.value
        }
        if (existing != null) return UploadResult.Stored(remoteId = existing, remoteSize = null)

        val document = documents.read(request.documentId)
        val uploadId = when (val uploaded = files.upload(token, request.file, request.displayName, request.mimeType)) {
            is Outcome.Stop -> return uploaded.result
            is Outcome.Value -> uploaded.value
        }

        val children = ArrayList<JsonObject>()
        children += NotionBlocks.fileBlock(uploadId)
        NotionBlocks.factsLine(document?.docType, document?.pageCount ?: 0, document?.tags.orEmpty())
            ?.let { children += NotionBlocks.paragraph(it) }
        // Under the facts, and within the first blocks a retry reads (see NotionPages.recent).
        children += NotionBlocks.paragraph(NotionBlocks.referenceOf(request.contentHash))
        children += NotionBlocks.textBlocks(document?.text.orEmpty(), NotionBlocks.MAX_CHILDREN - children.size)

        return when (val created = pages.create(token, parent, title, children)) {
            is Outcome.Stop -> created.result
            is Outcome.Value -> UploadResult.Stored(remoteId = created.value, remoteSize = null)
        }
    }

    /** The account a token and a parent page belong to, read from Notion, or the step that stopped the check. */
    private suspend fun verify(token: String, page: String): Outcome<Account> {
        val me = settle<JsonObject>(client.send(EgressPurpose.DESTINATION_AUTH, token, "GET", "/users/me")) { reply ->
            if (reply.isSuccess) Outcome.Value(objectOf(reply)) else Outcome.Stop(validationFailure(reply))
        }
        val bot = when (me) {
            is Outcome.Stop -> return Outcome.Stop(me.result)
            is Outcome.Value -> me.value
        }
        val botId = bot.string("id") ?: return Outcome.Stop(UploadResult.Failed(NotionReasons.BAD_REPLY))
        val account = bot.obj("bot")?.string("workspace_name") ?: bot.string("name")

        val shared = settle<Unit>(client.send(EgressPurpose.DESTINATION_AUTH, token, "GET", "/pages/$page")) { reply ->
            if (reply.isSuccess) Outcome.Value(Unit) else Outcome.Stop(validationFailure(reply))
        }
        if (shared is Outcome.Stop) return Outcome.Stop(shared.result)
        return Outcome.Value(Account(botId = botId, account = account))
    }

    private data class Account(val botId: String, val account: String?)

    private companion object {
        /** After the folder on the device and the email, which need no account. */
        const val ORDER = 40

        /** A check's refusal of the token is the person's to fix, so it is never reported as a sign-in the app can renew. */
        fun validationFailure(reply: HttpReply): UploadResult = when (val result = failureFor(reply)) {
            UploadResult.NeedsSignIn -> UploadResult.Failed(NotionReasons.TOKEN_REJECTED)
            else -> result
        }

        fun reasonOf(result: UploadResult): String = when (result) {
            is UploadResult.Failed -> result.reasonKey
            is UploadResult.Retry -> result.reasonKey
            UploadResult.NeedsSignIn -> NotionReasons.TOKEN_REJECTED
            is UploadResult.Stored, is UploadResult.Partial -> NotionReasons.REFUSED
        }
    }
}
