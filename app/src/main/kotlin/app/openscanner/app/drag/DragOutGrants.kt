// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import java.security.SecureRandom
import java.util.Base64

/** One thing a drag can carry out of the app: a whole document, or one page of it (FR-UX-014). */
sealed interface DragItem {
    data class Document(val documentId: String) : DragItem

    data class Page(val documentId: String, val pageId: String) : DragItem
}

/**
 * The addresses a drag uses: `doc/<documentId>/<token>` and `page/<documentId>/<pageId>/<token>`, relative to the provider's authority.
 * The token is the last segment, so the whole address is one path, which a drop's read grant covers.
 */
object DragOutPaths {
    const val DOCUMENT = "doc"
    const val PAGE = "page"

    /** A parsed address: what it names, and the token that was issued for it. */
    data class Parsed(val item: DragItem, val token: String)

    /** The path segments for [item] with [token] as the last one. */
    fun pathOf(item: DragItem, token: String): List<String> = when (item) {
        is DragItem.Document -> listOf(DOCUMENT, item.documentId, token)
        is DragItem.Page -> listOf(PAGE, item.documentId, item.pageId, token)
    }

    /** The item and token the segments name, or null for any address that is not one of ours, or has an empty part. */
    fun parse(segments: List<String>): Parsed? {
        val parsed = when {
            segments.size == 3 && segments[0] == DOCUMENT -> Parsed(DragItem.Document(segments[1]), segments[2])
            segments.size == 4 && segments[0] == PAGE -> Parsed(DragItem.Page(segments[1], segments[2]), segments[3])
            else -> null
        } ?: return null
        val ids = when (val item = parsed.item) {
            is DragItem.Document -> listOf(item.documentId)
            is DragItem.Page -> listOf(item.documentId, item.pageId)
        } + parsed.token
        return parsed.takeIf { ids.all { it.isNotBlank() } }
    }
}

/**
 * Hands out the tokens that let another app read one dragged item, for a short while (FR-UX-014).
 *
 * A token is issued when a drag starts, names exactly one item, and expires after [lifetimeMillis]. The receiving app can read that item
 * until then, and nothing else: a token for one document does not open another, and an address with a token that is not known or has
 * expired is refused. Tokens are random, so an address cannot be guessed.
 *
 * Thread-safe: a drag starts on the UI thread, and the provider reads on a binder thread.
 */
class DragGrants(
    private val clock: () -> Long = System::currentTimeMillis,
    private val lifetimeMillis: Long = DEFAULT_LIFETIME_MILLIS,
    private val newToken: () -> String = ::randomToken,
) {
    private class Grant(val item: DragItem, val expiresAt: Long)

    private val grants = HashMap<String, Grant>()

    init {
        require(lifetimeMillis > 0) { "A grant lasts for a positive time" }
    }

    /** A new token for [item], good until the lifetime ends. */
    @Synchronized
    fun issue(item: DragItem): String {
        dropExpired()
        val token = newToken()
        grants[token] = Grant(item, clock() + lifetimeMillis)
        return token
    }

    /** Whether [token] was issued for exactly [item] and has not expired. An expired token is forgotten when it is refused. */
    @Synchronized
    fun redeem(token: String, item: DragItem): Boolean {
        val grant = grants[token] ?: return false
        if (clock() >= grant.expiresAt) {
            grants.remove(token)
            return false
        }
        return grant.item == item
    }

    /** The number of tokens still held (for tests and for a diagnostics line). */
    @Synchronized
    fun held(): Int {
        dropExpired()
        return grants.size
    }

    private fun dropExpired() {
        val now = clock()
        grants.values.removeAll { now >= it.expiresAt }
    }

    companion object {
        /** Five minutes: a drop is read within seconds, so this covers a slow receiver and no more. */
        const val DEFAULT_LIFETIME_MILLIS: Long = 5 * 60 * 1000L
    }
}

private val tokenRandom = SecureRandom()

/** 18 random bytes, URL-safe base64 without padding: 24 characters that can sit in a path segment. */
private fun randomToken(): String {
    val bytes = ByteArray(18)
    tokenRandom.nextBytes(bytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
