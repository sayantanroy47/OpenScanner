// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Slack as a destination (FR-SND-014): each document is uploaded to one channel, with its title and the start of its text.
 *
 * The person pastes a bot token (`files:write`, `chat:write`) and the channel's id. The token is checked with `auth.test`, and the
 * channel with `conversations.info` when the token may read it, when the setup is finished ([finishConnect]). A send is Slack's
 * three-step upload: `files.getUploadURLExternal`, the bytes to that URL on Slack's file host, then `files.completeUploadExternal`,
 * which shares the file to the channel. Slack's `ok: false` errors are mapped to what the queue does, in [SlackErrors].
 *
 * Slack's own file upload is the only way a file can reach a channel with a bot. An incoming webhook carries text, not files.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class SlackDestination internal constructor(
    private val vault: SecretVault,
    private val client: SlackClient,
    private val documents: SlackDocuments,
    private val log: (String) -> Unit,
) : UploadDestination {
    @Inject
    constructor(vault: SecretVault, http: EgressHttp, documents: SlackSource) : this(
        vault = vault,
        client = SlackClient(http),
        documents = documents,
        log = { message -> Log.w(TAG, message) },
    )

    override val id: String = DestinationIds.SLACK

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_slack_label)

    /** Always offered: the setup is the person's own, and nothing in the build is needed. */
    override fun isOffered(): Boolean = true

    override suspend fun connection(): DestinationConnection = when {
        vault.read(SlackVaultNames.TOKEN) == null -> DestinationConnection.NotConnected
        vault.read(SlackVaultNames.SIGN_IN_AGAIN) != null -> DestinationConnection.SignInAgain
        else -> DestinationConnection.Connected(vault.read(SlackVaultNames.ACCOUNT))
    }

    /** The setup screen. It keeps what the person entered and returns; the check runs in [finishConnect]. */
    override fun connectIntent(context: Context): Intent = Intent(context, SlackSetupActivity::class.java)

    /** Checks a setup the person just entered. Returns true when the connection is kept. */
    override suspend fun finishConnect(): Boolean {
        val token = vault.read(SlackVaultNames.PENDING_TOKEN) ?: return false
        val channel = vault.read(SlackVaultNames.PENDING_CHANNEL)
        if (channel == null) {
            SlackVault.clearPending(vault)
            return false
        }
        return when (val checked = verify(token, channel)) {
            is Checked.Kept -> {
                SlackVault.clearPending(vault)
                vault.write(SlackVaultNames.TOKEN, token)
                vault.write(SlackVaultNames.CHANNEL, channel)
                if (checked.account != null) {
                    vault.write(SlackVaultNames.ACCOUNT, checked.account)
                } else {
                    vault.delete(SlackVaultNames.ACCOUNT)
                }
                vault.delete(SlackVaultNames.SIGN_IN_AGAIN)
                vault.delete(SlackVaultNames.LAST_ERROR)
                true
            }

            is Checked.Refused -> {
                // A check that could not reach Slack keeps the token the person pasted, as Notion's does, so it need not be pasted again.
                if (!checked.retryable) SlackVault.clearPending(vault)
                vault.write(SlackVaultNames.LAST_ERROR, checked.reason)
                false
            }
        }
    }

    override suspend fun connectProblem(): Int? =
        if (vault.read(SlackVaultNames.TOKEN) == null) slackErrorText(vault.read(SlackVaultNames.LAST_ERROR)) else null

    override suspend fun disconnect() = SlackVault.forget(vault)

    override suspend fun upload(request: UploadRequest): UploadResult {
        val outcome = send(request)
        if (outcome is UploadResult.NeedsSignIn) vault.write(SlackVaultNames.SIGN_IN_AGAIN, "1")
        return outcome
    }

    private suspend fun send(request: UploadRequest): UploadResult {
        if (!request.file.isFile) return UploadResult.Failed(SlackReasons.FILE_MISSING)
        val token = vault.read(SlackVaultNames.TOKEN) ?: return UploadResult.NeedsSignIn
        val channel = vault.read(SlackVaultNames.CHANNEL) ?: return UploadResult.Failed(SlackReasons.NOT_CHOSEN)
        val size = request.file.length()

        // A final call whose reply was lost leaves the uploaded file in the record. This attempt does not upload it again: the file is
        // taken as sent when Slack already shares it, and shared now when it does not yet.
        val pendingKey = SlackVaultNames.PENDING_FILE + request.contentHash
        vault.read(pendingKey)?.let { pendingFile ->
            when (val info = client.query(EgressPurpose.DESTINATION_UPLOAD, token, "files.info", mapOf("file" to pendingFile))) {
                is Answer.Ok -> {
                    if (sharedTo(info.json, channel)) {
                        vault.delete(pendingKey)
                        return UploadResult.Stored(remoteId = pendingFile, remoteSize = size)
                    }
                    return share(token, channel, pendingFile, request, size, pendingKey)
                }

                is Answer.Refused -> {
                    // A file Slack no longer has is uploaded afresh below; any other refusal ends the attempt as a send's refusal does.
                    if (info.error != SLACK_FILE_NOT_FOUND) return SlackErrors.result(info.error, info.status, info.retryAfterMillis, log)
                    vault.delete(pendingKey)
                }

                is Answer.Unreached -> {
                    return info.result
                }
            }
        }

        // Step 1: Slack reserves a file and gives the address its bytes go to.
        val ticket = when (
            val answer = client.call(
                EgressPurpose.DESTINATION_UPLOAD,
                token,
                "files.getUploadURLExternal",
                mapOf("filename" to request.displayName, "length" to size.toString()),
            )
        ) {
            is Answer.Ok -> answer.json
            is Answer.Refused -> return SlackErrors.result(answer.error, answer.status, answer.retryAfterMillis, log)
            is Answer.Unreached -> return answer.result
        }
        val target = ticket.string("upload_url") ?: return UploadResult.Failed(SlackReasons.BAD_REPLY)
        val fileId = ticket.string("file_id") ?: return UploadResult.Failed(SlackReasons.BAD_REPLY)
        // The bytes go only to Slack's own file host: a reply that names another one is refused before anything is sent.
        if (!client.trusts(target)) {
            log("Slack named an upload address outside its file host; nothing was sent.")
            return UploadResult.Failed(SlackReasons.UPLOAD_REFUSED)
        }

        // Step 2: the bytes, to that address.
        when (val sent = client.sendBytes(EgressPurpose.DESTINATION_UPLOAD, target, request.mimeType, request.file)) {
            is EgressResult.Blocked -> {
                return UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED)
            }

            is EgressResult.Failed -> {
                return UploadResult.Retry(SlackReasons.NETWORK)
            }

            is EgressResult.Sent -> {
                val reply = sent.value
                if (!reply.isSuccess) {
                    return if (reply.code >= HTTP_SERVER_ERROR || reply.code == HTTP_TOO_MANY_REQUESTS) {
                        UploadResult.Retry(SlackReasons.UNAVAILABLE, retryAfterMillis(reply))
                    } else {
                        UploadResult.Failed(SlackReasons.REFUSED)
                    }
                }
            }
        }

        // Recorded before the share, so a share whose reply is lost is found on the next attempt rather than uploaded again.
        vault.write(pendingKey, fileId)
        return share(token, channel, fileId, request, size, pendingKey)
    }

    /**
     * Shares the uploaded file [fileId] to [channel], with its title and the start of its text. Slack takes this call once. Its record
     * is removed once Slack has answered; a lost reply keeps it, for the next attempt to find.
     */
    private suspend fun share(
        token: String,
        channel: String,
        fileId: String,
        request: UploadRequest,
        size: Long,
        pendingKey: String,
    ): UploadResult {
        val title = NameOf.titleOf(request.displayName)
        val comment = initialComment(title, documents.textOf(request.documentId))
        val files = buildJsonArray {
            add(
                buildJsonObject {
                    put("id", fileId)
                    put("title", title)
                },
            )
        }
        return when (
            val done = client.call(
                EgressPurpose.DESTINATION_UPLOAD,
                token,
                "files.completeUploadExternal",
                mapOf("files" to files.toString(), "channel_id" to channel, "initial_comment" to comment),
            )
        ) {
            is Answer.Ok -> {
                vault.delete(pendingKey)
                UploadResult.Stored(remoteId = fileId, remoteSize = size)
            }

            is Answer.Refused -> {
                val result = SlackErrors.result(done.error, done.status, done.retryAfterMillis, log)
                // A wait Slack asked for keeps the record too: the next attempt shares the uploaded file rather than uploading it again.
                if (result !is UploadResult.Retry) vault.delete(pendingKey)
                result
            }

            is Answer.Unreached -> {
                done.result
            }
        }
    }

    /** Whether a `files.info` reply says the file is shared to [channel], in the channel list or among the public shares. */
    private fun sharedTo(json: JsonObject, channel: String): Boolean {
        val file = json.obj("file") ?: return false
        val inChannels = (file["channels"] as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == channel } == true
        val inPublic = file.obj("shares")?.obj("public")?.containsKey(channel) == true
        return inChannels || inPublic
    }

    /**
     * Checks the token with `auth.test` and the channel with `conversations.info`. A token Slack refuses is a refusal; a channel
     * the bot cannot read is accepted when the token simply lacks the scope to read it, and refused when Slack says it is not there.
     */
    private suspend fun verify(token: String, channel: String): Checked {
        val auth = client.call(EgressPurpose.DESTINATION_AUTH, token, "auth.test", emptyMap())
        val workspace = when (auth) {
            is Answer.Ok -> auth.json.string("team")
            is Answer.Refused -> return Checked.Refused(refusalReason(auth.error))
            is Answer.Unreached -> return Checked.Refused(reasonOf(auth.result), retryable = auth.result is UploadResult.Retry)
        }
        val info = client.query(EgressPurpose.DESTINATION_AUTH, token, "conversations.info", mapOf("channel" to channel))
        val channelName = when (info) {
            is Answer.Ok -> {
                info.json.obj("channel")?.string("name")
            }

            is Answer.Refused -> {
                if (info.error == "channel_not_found") return Checked.Refused(SlackReasons.CHANNEL_NOT_FOUND)
                log("Slack did not confirm the channel (${info.error}); it is kept as given.")
                null
            }

            is Answer.Unreached -> {
                return Checked.Refused(reasonOf(info.result), retryable = info.result is UploadResult.Retry)
            }
        }
        val account = listOfNotNull(workspace, channelName?.let { "#$it" }).joinToString(" · ").ifEmpty { null }
        return Checked.Kept(account)
    }

    private fun refusalReason(error: String): String = if (error in
        SlackErrors.SIGN_IN
    )
        SlackReasons.TOKEN_REJECTED
    else
        SlackReasons.REFUSED

    private fun reasonOf(result: UploadResult): String = when (result) {
        is UploadResult.Failed -> result.reasonKey
        is UploadResult.Retry -> result.reasonKey
        UploadResult.NeedsSignIn -> SlackReasons.TOKEN_REJECTED
        is UploadResult.Stored, is UploadResult.Partial -> SlackReasons.REFUSED
    }

    private sealed interface Checked {
        class Kept(val account: String?) : Checked

        /** [retryable] is true when the check could not reach Slack, so the answer is not a refusal of the token or channel. */
        class Refused(val reason: String, val retryable: Boolean = false) : Checked
    }

    private companion object {
        /** After Notion, in the order the share sheet lists the services that need an account. */
        const val ORDER = 45
        const val TAG = "OpenScanner.Slack"
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500

        /** The error Slack answers `files.info` with for a file it no longer has. */
        const val SLACK_FILE_NOT_FOUND = "file_not_found"

        /** The message's text: the title, then the start of the document's text (300 characters, never a split surrogate pair). */
        fun initialComment(title: String, text: String): String {
            val start = text.trim()
            if (start.isEmpty()) return title
            var end = minOf(start.length, COMMENT_TEXT_CHARS)
            if (end < start.length && start[end - 1].isHighSurrogate()) end -= 1
            return "$title\n\n${start.substring(0, end)}"
        }

        const val COMMENT_TEXT_CHARS = 300
    }
}

/** The file's name without its extension, as the file's title on Slack. */
private object NameOf {
    fun titleOf(displayName: String): String {
        val stem = displayName.substringBeforeLast('.', displayName).trim()
        return stem.ifEmpty { displayName.trim() }.ifEmpty { "Scan" }
    }
}
