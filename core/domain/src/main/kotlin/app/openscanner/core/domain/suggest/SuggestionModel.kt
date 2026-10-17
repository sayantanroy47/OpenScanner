// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.DocumentId
import java.security.MessageDigest

/**
 * The kinds of suggestion the inbox shows (M6 6.1-01, FR-AI-002).
 *
 * The kinds are ids, not an enum, so a new kind is one more id and one more [SuggestionSource]: the store, the inbox and the
 * history take any id. The inbox draws a kind it does not know with a generic card, so an old build never hides a newer kind.
 * A `FIELD:<id>` kind is a custom typed field (FR-AI-007), so the set of field kinds grows with the person's own fields.
 */
object SuggestionKinds {
    const val NAME = "NAME"
    const val DATE = "DATE"
    const val ISSUER = "ISSUER"
    const val TITLE = "TITLE"
    const val CORRESPONDENT = "CORRESPONDENT"
    const val FOLDER = "FOLDER"
    const val TAG = "TAG"
    const val TYPE = "TYPE"

    /** A rule whose match was unsure, waiting in the rule log for Apply or Dismiss (M6 6.5 integration). */
    const val RULE = "RULE"

    private const val FIELD_PREFIX = "FIELD:"

    /** The kind of a custom typed field's suggestion. */
    fun field(fieldId: String): String = FIELD_PREFIX + fieldId

    /** The field id of a `FIELD:<id>` kind, or null for any other kind. */
    fun fieldIdOf(kind: String): String? = if (kind.startsWith(FIELD_PREFIX)) kind.removePrefix(FIELD_PREFIX) else null

    /** The kinds the personal classifier proposes. Their accept is a learning event, and they never apply on their own. */
    val LEARNED: Set<String> = setOf(FOLDER, TAG, TYPE, CORRESPONDENT)
}

/** Where a suggestion stands. Only [PENDING] rows are in the inbox. */
enum class SuggestionStatus { PENDING, ACCEPTED, REJECTED }

/**
 * Why a suggestion is made, as a code the inbox turns into a plain-language sentence (FR-AI-002: every suggestion has a "why").
 *
 * [code] names the reason; [detail] is the text it quotes or the name it refers to, if any. The domain never holds the sentence
 * itself: the sentences are string resources of the inbox, so they can be translated. It is stored as one string, `code` then a
 * unit separator then `detail`, so the suggestion table needs no column for it.
 */
data class Reason(val code: String, val detail: String = "") {
    fun encode(): String = if (detail.isEmpty()) code else code + SEPARATOR + detail

    companion object {
        private const val SEPARATOR = '\u001F'

        const val DATE_LABELLED = "DATE_LABELLED"
        const val DATE_UNLABELLED = "DATE_UNLABELLED"
        const val ISSUER_LETTERHEAD = "ISSUER_LETTERHEAD"
        const val ISSUER_ADDRESS = "ISSUER_ADDRESS"
        const val TITLE_LINE = "TITLE_LINE"
        const val TITLE_LABELLED = "TITLE_LABELLED"
        const val NAME_FROM_TEXT = "NAME_FROM_TEXT"
        const val IDENTIFIER_IBAN = "IDENTIFIER_IBAN"
        const val IDENTIFIER_TAX_ID = "IDENTIFIER_TAX_ID"
        const val LETTERHEAD_CORRESPONDENT = "LETTERHEAD_CORRESPONDENT"
        const val LOGO_MATCH = "LOGO_MATCH"
        const val RULE_HELD = "RULE_HELD"
        const val REPEATED_ISSUER = "REPEATED_ISSUER"
        const val LEARNED_LABEL = "LEARNED_LABEL"
        const val CUSTOM_LABELLED = "CUSTOM_LABELLED"
        const val CUSTOM_FROM_DATE = "CUSTOM_FROM_DATE"

        fun decode(raw: String): Reason {
            val at = raw.indexOf(SEPARATOR)
            return if (at < 0) Reason(raw) else Reason(raw.substring(0, at), raw.substring(at + 1))
        }
    }
}

/** Where a suggestion's value was read: the page and the box on it, which is the source crop the inbox shows. */
data class Evidence(
    val pageId: String,
    val pageIndex: Int,
    val box: PageBox,
)

/**
 * One thing a source proposes, before the policy decides whether it applies or waits in the inbox.
 *
 * - [validated]: a validator passed (a checksum such as IBAN mod-97, an exact match on a stored identifier, a value that parses as
 *   the custom field's kind). Only validated proposals can apply on their own.
 * - [learned]: the personal classifier made it. A learned proposal never applies on its own (NFR-AI-003).
 */
data class Proposal(
    val kind: String,
    val value: String,
    val confidence: Float,
    val reason: Reason,
    val targetId: String? = null,
    val evidence: Evidence? = null,
    val validated: Boolean = false,
    val learned: Boolean = false,
)

/** A stored suggestion, as the inbox reads it. */
data class Suggestion(
    val id: String,
    val documentId: DocumentId,
    val kind: String,
    val value: String,
    val targetId: String?,
    val confidence: Float,
    val reason: Reason,
    val evidence: Evidence?,
    val status: SuggestionStatus,
    val createdAt: Long,
    val resolvedAt: Long?,
)

/** What the policy does with one proposal. */
enum class Route { APPLY, SUGGEST }

/**
 * The rule that keeps AI changes from landing unreviewed (FR-AI-002, NFR-AI-001, NFR-AI-003).
 *
 * A proposal applies on its own only when it is validated, it is at least [AUTO_APPLY] confident, and it is not a learned guess.
 * Everything else waits in the inbox. A learned guess needs a tap every time, whatever its confidence.
 */
object SuggestionPolicy {
    /** The confidence a validated proposal needs to apply on its own. */
    const val AUTO_APPLY: Float = 0.8f

    /** The least posterior probability a learned guess needs to be offered at all. */
    const val LEARN_OFFER: Float = 0.6f

    fun route(proposal: Proposal): Route = when {
        proposal.learned -> Route.SUGGEST
        proposal.validated && proposal.confidence >= AUTO_APPLY -> Route.APPLY
        else -> Route.SUGGEST
    }
}

/**
 * The id of a suggestion: a digest of the document, the kind and the value. The same proposal always has the same id, so storing it
 * twice keeps one row, and a suggestion the person rejected stays rejected when the document is read again.
 */
fun suggestionId(documentId: String, kind: String, value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$documentId|$kind|$value".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(40)
}
