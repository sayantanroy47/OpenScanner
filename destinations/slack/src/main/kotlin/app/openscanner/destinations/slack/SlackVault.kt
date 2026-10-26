// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.core.security.SecretVault

/**
 * The names this destination keeps in the [SecretVault] (phase 7.4, FR-SND-014).
 *
 * The bot token is a secret. The channel, the workspace's name and the channel's name are kept beside it, because the vault is the
 * destination's one store. `pending.*` holds a set-up the person just entered; [SlackDestination.finishConnect] checks it with Slack
 * and then deletes it.
 */
internal object SlackVaultNames {
    const val TOKEN = "slack.bot_token"
    const val CHANNEL = "slack.channel"
    const val ACCOUNT = "slack.account"
    const val SIGN_IN_AGAIN = "slack.sign_in_again"
    const val LAST_ERROR = "slack.last_error"
    const val PENDING_TOKEN = "slack.pending.token"
    const val PENDING_CHANNEL = "slack.pending.channel"

    /** The prefix of the record of a file uploaded but not yet shared, by the document's content hash (see the final share). */
    const val PENDING_FILE = "slack.pending.file."
}

/** Setting a connection up and taking it down. */
internal object SlackVault {
    /** Keeps what the setup screen was given until the next check. Nothing is sent by this. */
    fun stage(vault: SecretVault, token: String, channel: String) {
        vault.write(SlackVaultNames.PENDING_TOKEN, token)
        vault.write(SlackVaultNames.PENDING_CHANNEL, channel)
    }

    fun clearPending(vault: SecretVault) {
        vault.delete(SlackVaultNames.PENDING_TOKEN)
        vault.delete(SlackVaultNames.PENDING_CHANNEL)
    }

    /** Forgets the connection. Nothing is sent to Slack until the person connects again. */
    fun forget(vault: SecretVault) {
        clearPending(vault)
        listOf(
            SlackVaultNames.TOKEN,
            SlackVaultNames.CHANNEL,
            SlackVaultNames.ACCOUNT,
            SlackVaultNames.SIGN_IN_AGAIN,
            SlackVaultNames.LAST_ERROR,
        ).forEach(vault::delete)
    }
}

/**
 * The reason keys this destination reports. The Sending list turns each into words (`os_feature_sendto_impl_reason_slack_*`), and the
 * setup screen turns the check's keys into words of its own.
 */
internal object SlackReasons {
    const val RATE_LIMITED = "slack_rate_limited"
    const val UNAVAILABLE = "slack_unavailable"
    const val NETWORK = "slack_network"

    /** The bot lacks a scope the upload needs (files:write, chat:write). Not retried: the person changes the app's scopes. */
    const val MISSING_SCOPE = "slack_missing_scope"

    /** The channel is gone, or the bot is not in it (`not_in_channel`). The person invites the bot, or picks another channel. */
    const val CHANNEL = "slack_channel"

    /** The check found no such channel. */
    const val CHANNEL_NOT_FOUND = "slack_channel_not_found"

    /** The workspace has no room for another file. */
    const val STORAGE_FULL = "slack_storage_full"

    /** Slack refused the file itself: its type or size. */
    const val REJECTED = "slack_rejected"

    /** Slack refused for a reason this app does not name; the error is in the log. */
    const val REFUSED = "slack_refused"
    const val BAD_REPLY = "slack_bad_reply"

    /** Where Slack asked for the bytes is not Slack's file host, so the bytes are not sent. */
    const val UPLOAD_REFUSED = "slack_upload_refused"
    const val NOT_CHOSEN = "slack_not_chosen"
    const val FILE_MISSING = "slack_file_missing"

    /** The token the person entered was refused when checked. */
    const val TOKEN_REJECTED = "slack_token_rejected"
}
