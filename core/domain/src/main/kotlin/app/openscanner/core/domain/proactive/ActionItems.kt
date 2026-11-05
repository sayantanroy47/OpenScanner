// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.Grounding
import java.time.LocalDate
import java.util.Locale

/** What a line asks the reader to do (FR-AI-011): sign, pay, reply, return, bring something, call, or confirm. */
enum class ActionKind { SIGN, PAY, REPLY, RETURN, BRING, CALL, CONFIRM }

/**
 * A line that asks the reader to do something, found in a document's text (M6 6.3, FR-AI-011).
 *
 * [literal] is the whole line as written, so the person sees the request in the document's own words. [itemKey] is the line's
 * letters and digits in lower case: the same request on the same line is one action, however the spacing came out.
 */
data class ActionCandidate(
    val kind: ActionKind,
    val pageIndex: Int,
    val literal: String,
    val itemKey: String,
    val confidence: Float,
    /**
     * The date a reply or a return is asked for by ("reply by 5 November"), or null. It belongs to the request, not to the due
     * list: a request with a date is not a reminder candidate of its own (A3-016).
     */
    val byDate: LocalDate? = null,
)

/**
 * Finds the requests in a document's text that are not dates: "Please sign and return the enclosed form", "Bitte überweisen Sie
 * den Betrag", "Merci de répondre avant le 5", "Por favor pague antes del viernes" (M6 6.3, FR-AI-011).
 *
 * A request is a fixed phrase in one of four languages (English, German, French, Spanish). Its kind is the first kind whose phrase
 * is found on the line, in the order of [KIND_ORDER], so "please pay" is a payment and "call us to confirm" is a call. The phrase
 * must be on the page inside its box ([Grounding]), and the line it sits on becomes the action's literal, so an action is only ever
 * a line the page carries. A phrase that starts the line is a clearer request than one in the middle of a sentence, so it counts
 * for more; a request on a later page counts for a little less. Below [MIN_CONFIDENCE] nothing is kept.
 *
 * Hindi written in Latin script is not read: the app's own text is English only, so no Hindi reading is shipped yet.
 */
object ActionItemFinder {
    /** The least confidence a request needs to be suggested. */
    const val MIN_CONFIDENCE: Float = 0.5f

    /** The longest literal kept, so a long paragraph is cut at the line it started on and not carried whole. */
    const val MAX_LITERAL: Int = 160

    private const val BASE = 0.6f
    private const val LEADING_PHRASE = 0.2f
    private const val LATER_PAGE = -0.05f

    /** A line needs at least this many letters to be a request worth showing. */
    private const val MIN_LETTERS = 6

    private val KIND_ORDER = listOf(
        ActionKind.SIGN,
        ActionKind.PAY,
        ActionKind.REPLY,
        ActionKind.RETURN,
        ActionKind.BRING,
        ActionKind.CALL,
        ActionKind.CONFIRM,
    )

    /**
     * Every request across [pages], one per line and kind, in page order. [locale] and [today] are the reader's own, for the date a
     * reply or a return is asked for by.
     */
    fun find(pages: List<ExtractionPage>, locale: Locale = Locale.UK, today: LocalDate = LocalDate.now()): List<ActionCandidate> {
        val best = LinkedHashMap<String, ActionCandidate>()
        for (page in pages.sortedBy { it.pageIndex }) {
            for (line in linesOf(page)) {
                if (line.text.count { it.isLetter() } < MIN_LETTERS) continue
                val (kind, match) = kindOf(line.text) ?: continue
                val box = line.boxOf(match.range.first, match.range.last + 1) ?: continue
                if (!Grounding.literalAt(page.text, box, match.value)) continue
                var confidence = BASE
                if (match.range.first <= LEADING_WINDOW) confidence += LEADING_PHRASE
                if (page.pageIndex > 0) confidence += LATER_PAGE
                if (confidence < MIN_CONFIDENCE) continue
                val literal = line.text.trim().take(MAX_LITERAL)
                val key = Grounding.key(literal)
                val byDate = if (kind == ActionKind.REPLY || kind == ActionKind.RETURN) {
                    byDateOf(line.text, match, locale, today)
                } else {
                    null
                }
                val candidate = ActionCandidate(
                    kind = kind,
                    pageIndex = page.pageIndex,
                    literal = literal,
                    itemKey = key,
                    confidence = confidence.coerceIn(0f, 1f),
                    byDate = byDate,
                )
                val previous = best[key]
                if (previous == null || candidate.confidence > previous.confidence) best[key] = candidate
            }
        }
        return best.values.toList()
    }

    /**
     * The date a request's phrase asks for ("reply by 5 November", "please reply" followed by "by 5 November"), read only when it
     * comes straight after the word "by", so a date further along the line is not taken as the deadline.
     */
    private fun byDateOf(text: String, match: MatchResult, locale: Locale, today: LocalDate): LocalDate? {
        val after = text.substring(match.range.last + 1)
        val dateText = if (match.value.endsWith("by", ignoreCase = true)) {
            after
        } else {
            BY_PREFIX.find(after)?.let { after.substring(it.range.last + 1) } ?: return null
        }
        val found = DateParser.find(dateText, locale, today).firstOrNull() ?: return null
        return if (found.start <= BY_DATE_WINDOW) found.date else null
    }

    private val BY_PREFIX = Regex("""(?iu)^\s*by\s+""")

    /** How many characters may come between "by" and the date it introduces. */
    private const val BY_DATE_WINDOW = 1

    /** The kind a line asks for, and the phrase that said so, or null when no phrase is on it. */
    private fun kindOf(text: String): Pair<ActionKind, MatchResult>? {
        for (kind in KIND_ORDER) {
            val match = PATTERNS.getValue(kind).find(text) ?: continue
            return kind to match
        }
        return null
    }

    /** A phrase that starts within this many characters of the line's start counts as leading it. */
    private const val LEADING_WINDOW = 2

    private val PATTERNS: Map<ActionKind, Regex> = mapOf(
        ActionKind.SIGN to Regex(
            """(?iu)(?<!\p{L})(sign\s+(and|&)\s+(return|send)|please\s+sign|signature\s+(required|needed)|sign\s+here|""" +
                """unterschreiben\s+sie|bitte\s+unterschreib\w*|unterschrieben\s+zur(ü|ue)ck|firmen?\s+sie|""" +
                """signez|veuillez\s+signer|merci\s+de\s+signer|por\s+favor\s+firm\w*|firme\s+y\s+devuelva|firmar\s+y\s+devolver)(?!\p{L})""",
        ),
        ActionKind.PAY to Regex(
            """(?iu)(?<!\p{L})(please\s+pay|pay\s+(by|now|within)|payment\s+(required|needed)|bitte\s+(zahlen|überweisen|ueberweisen)|""" +
                """zahlen\s+sie|überweisen\s+sie|ueberweisen\s+sie|veuillez\s+payer|merci\s+de\s+payer|payez|por\s+favor\s+pague|""" +
                """pague\s+(hasta|antes|por|el)|pagar\s+antes)(?!\p{L})""",
        ),
        ActionKind.REPLY to Regex(
            """(?iu)(?<!\p{L})(reply\s+by|please\s+reply|respond\s+by|please\s+respond|antworten\s+sie|bitte\s+antworten|""" +
                """rückmeldung|rueckmeldung|veuillez\s+répondre|veuillez\s+repondre|merci\s+de\s+répondre|répondez|repondez|""" +
                """por\s+favor\s+responda|responda\s+antes)(?!\p{L})""",
        ),
        ActionKind.RETURN to Regex(
            """(?iu)(?<!\p{L})(return\s+(this|the|a|it|to\s+us|by)|send\s+(it\s+)?back|please\s+return|zurücksenden|zurueckzusenden|""" +
                """bitte\s+zurück\w*|bitte\s+zurueck\w*|renvoyez|retournez|veuillez\s+retourner|devuelva|por\s+favor\s+devuelv\w*)(?!\p{L})""",
        ),
        ActionKind.BRING to Regex(
            """(?iu)(?<!\p{L})(bring\s+(this|the|it|with|your)|please\s+bring|bringen\s+sie|bitte\s+mitbringen|apportez|""" +
                """veuillez\s+apporter|por\s+favor\s+traiga|traiga\s+su)(?!\p{L})""",
        ),
        ActionKind.CALL to Regex(
            """(?iu)(?<!\p{L})(call\s+us|please\s+call|call\s+to\s+confirm|phone\s+us|rufen\s+sie\s+(uns|an)|bitte\s+anrufen|""" +
                """appelez|téléphonez|telephonez|llame|llámenos|llamenos|por\s+favor\s+llame)(?!\p{L})""",
        ),
        ActionKind.CONFIRM to Regex(
            """(?iu)(?<!\p{L})(please\s+confirm|confirm\s+(your|this|receipt|by)|bestätigen\s+sie|bitte\s+bestätigen|bestaetigen\s+sie|""" +
                """confirmez|veuillez\s+confirmer|confirme\s+(su|la|el)|por\s+favor\s+confirme)(?!\p{L})""",
        ),
    )
}
