// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.security.SecretVault

/**
 * The names this destination keeps in the [SecretVault] (phase 7.4, FR-SND-014).
 *
 * The integration token is a secret, so it is sealed like a Drive refresh token. The parent page id, the bot's id and the
 * workspace name are kept beside it, because the vault is the destination's one store. The `pending.*` names hold a set-up the
 * person just entered: [NotionDestination.finishConnect] checks it with Notion and then deletes it, so a token is never kept
 * unchecked.
 */
internal object NotionVaultNames {
    const val TOKEN = "notion.token"
    const val PAGE = "notion.parent_page"
    const val BOT_ID = "notion.bot_id"
    const val ACCOUNT = "notion.account"

    /** Present when Notion refused the stored token: the person is asked to connect again, not to set up. */
    const val SIGN_IN_AGAIN = "notion.sign_in_again"

    /** The reason key of the last check that failed, shown on the setup screen. */
    const val LAST_ERROR = "notion.last_error"

    const val PENDING_TOKEN = "notion.pending.token"
    const val PENDING_PAGE = "notion.pending.page"
}

/** Setting a connection up and taking it down. */
internal object NotionVault {
    /** Keeps what the setup screen was given until the next check. Nothing is sent by this. */
    fun stage(vault: SecretVault, token: String, pageId: String) {
        vault.write(NotionVaultNames.PENDING_TOKEN, token)
        vault.write(NotionVaultNames.PENDING_PAGE, pageId)
    }

    fun clearPending(vault: SecretVault) {
        vault.delete(NotionVaultNames.PENDING_TOKEN)
        vault.delete(NotionVaultNames.PENDING_PAGE)
    }

    /** Forgets the connection and every trace of it. Nothing is sent to Notion until the person connects again. */
    fun forget(vault: SecretVault) {
        clearPending(vault)
        listOf(
            NotionVaultNames.TOKEN,
            NotionVaultNames.PAGE,
            NotionVaultNames.BOT_ID,
            NotionVaultNames.ACCOUNT,
            NotionVaultNames.SIGN_IN_AGAIN,
            NotionVaultNames.LAST_ERROR,
        ).forEach(vault::delete)
    }
}

/**
 * The reason keys this destination reports in [app.openscanner.feature.sendto.api.UploadResult]. The Sending list turns each into
 * words (`os_feature_sendto_impl_reason_notion_*`), and the setup screen turns the check's keys into words of its own.
 */
internal object NotionReasons {
    const val RATE_LIMITED = "notion_rate_limited"
    const val UNAVAILABLE = "notion_unavailable"
    const val NETWORK = "notion_network"

    /** Notion cannot see the parent page (or the file): the person has not shared the page with the integration. */
    const val PAGE_NOT_SHARED = "notion_page_not_shared"

    /** Notion refused the content: a request it could not accept (a file over its limit, a block it does not take). */
    const val REJECTED = "notion_rejected"
    const val REFUSED = "notion_refused"
    const val BAD_REPLY = "notion_bad_reply"

    /** No parent page has been set up. */
    const val NOT_CHOSEN = "notion_not_chosen"

    /** The file the queue prepared is no longer on the device. */
    const val FILE_MISSING = "notion_file_missing"

    /** The token the person entered was refused when checked. */
    const val TOKEN_REJECTED = "notion_token_rejected"
}
