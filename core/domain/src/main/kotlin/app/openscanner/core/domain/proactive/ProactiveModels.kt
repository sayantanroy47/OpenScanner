// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import java.time.LocalDate

/** What a dated line is about (FR-AI-011): a payment due, a licence or warranty that runs out, an appointment, a renewal. */
enum class DueKind { DUE, EXPIRY, APPOINTMENT, RENEWAL }

/**
 * Where a due date stands. `SUGGESTED`: read from the text, nothing done. `REMINDER_SET`: the person asked for a reminder.
 * `DISMISSED`: the person waved it away, and a later reading of the same text does not suggest it again. `FIRED`: the reminder went
 * off and was shown, so it is no longer waiting; the list must not read it as "reminder set".
 */
enum class DueState { SUGGESTED, REMINDER_SET, DISMISSED, FIRED }

/** A due date kept for a document, with its state (FR-AI-011). */
data class DueRecord(
    val id: Long,
    val documentId: DocumentId,
    val kind: DueKind,
    val date: LocalDate,
    val literal: String,
    val pageIndex: Int,
    val confidence: Float,
    val state: DueState,
    /** When the reminder fires, in epoch milliseconds; null until one is set. */
    val reminderAt: Long?,
)

/** A request kept for a document, with the state the person gave it (FR-AI-011). Its states are those of a due date. */
data class ActionRecord(
    val id: Long,
    val documentId: DocumentId,
    val kind: ActionKind,
    val literal: String,
    val itemKey: String,
    val pageIndex: Int,
    val confidence: Float,
    val state: DueState,
    /** When the reminder fires, in epoch milliseconds; null until one is set. */
    val reminderAt: Long?,
)

/** A page's perceptual hash and blank-page verdict (FR-AI-016). */
data class PageFingerprint(
    val pageId: String,
    val pageIndex: Int,
    val dhash: Long,
    val blank: Boolean,
)

/**
 * How one document relates to another (FR-AI-015). A link is "from is a [kind] of to": an invoice is a [LinkKind.PAYMENT_FOR] a
 * bill, a service visit is a [LinkKind.SERVICE_FOR] a product, an addendum [LinkKind.AMENDS] a contract.
 */
enum class LinkKind {
    RELATED,
    REPLY_TO,
    PAYMENT_FOR,
    WARRANTY_FOR,
    SERVICE_FOR,
    AMENDS,
    ;

    companion object {
        /** The kind a stored name reads as; an unknown name from a newer build reads as [RELATED]. */
        fun parse(name: String): LinkKind = entries.firstOrNull { it.name == name } ?: RELATED
    }
}

/** A link the person made between two documents. */
data class DocumentLink(
    val from: DocumentId,
    val to: DocumentId,
    val kind: LinkKind,
)

/** Why a document is "See also": it shares a reference number, an issuer, or distinctive words with this one (FR-AI-015). */
enum class RelatedReason { SHARED_REFERENCE, SAME_ISSUER, SIMILAR_WORDS }

/** A document that is related to this one, with the reasons it is (FR-AI-015). */
data class RelatedMatch(
    val documentId: DocumentId,
    val reasons: Set<RelatedReason>,
    val score: Int,
)

/**
 * A document that may be a duplicate of this one (FR-AI-016): how many of this document's pages have a close match among the other's,
 * out of the larger page count of the two, and how alike their text is.
 */
data class DuplicateMatch(
    val documentId: DocumentId,
    val matchedPages: Int,
    val comparedPages: Int,
    val textSimilarity: Float,
) {
    val matchedFraction: Float get() = matchedPages.toFloat() / comparedPages
}

/** One step of a link chain, counted from the document it starts at (FR-AI-015). */
data class ChainStep(
    val documentId: DocumentId,
    val depth: Int,
    /** The link that brought the chain to this document, or null for the document it starts at. */
    val kind: LinkKind?,
    /** True when the link points from the previous step to this one, false when it points back. */
    val forward: Boolean,
)

/** What the page numbers of a document say about its pages (FR-AI-016): which are missing, which repeat, which are blank. */
data class PageSetReport(
    /** How many pages carried a page number. */
    val numbered: Int,
    /** The total the document's pages say they make, when they agree; null when no page says. */
    val expectedTotal: Int?,
    /** Page numbers that should exist and do not, ascending. */
    val missing: List<Int>,
    /** Page numbers that more than one page carries, ascending. */
    val duplicated: List<Int>,
    /** Indexes (0-based) of pages with no text and almost no ink. */
    val blankPages: List<Int>,
) {
    val hasWarnings: Boolean get() = missing.isNotEmpty() || duplicated.isNotEmpty() || blankPages.isNotEmpty()

    companion object {
        val NONE = PageSetReport(
            numbered = 0,
            expectedTotal = null,
            missing = emptyList(),
            duplicated = emptyList(),
            blankPages = emptyList(),
        )
    }
}

/** Everything the document screen says about a document's relations and pages, worked out from what was stored. */
data class DocumentReport(
    val pageSet: PageSetReport,
    val duplicates: List<DuplicateMatch>,
    val related: List<RelatedMatch>,
)
