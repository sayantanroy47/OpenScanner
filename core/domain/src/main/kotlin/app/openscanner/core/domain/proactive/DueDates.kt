// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.Grounding
import java.time.LocalDate
import java.util.Locale

/** A dated line read from a document's text, grounded on its page (FR-AI-011, NFR-AI-001). */
data class DueCandidate(
    val kind: DueKind,
    val date: LocalDate,
    val pageIndex: Int,
    /** The date as written on the page. */
    val literal: String,
    val confidence: Float,
)

/**
 * Finds the due dates, expiries, appointments and renewals written in a document's text (M6 6.3, FR-AI-011).
 *
 * A date is a candidate only when a word that names its kind stands on the same line: `Due 17.10.2026`, `Valid until 3 Nov 2027`,
 * `Appointment: 9 May 2027`, `Renewal date 1/2/2027`. The date itself comes from [DateParser], the same reader the naming
 * stage uses, and it is kept only when [Grounding] finds its text on the page inside its box. A line about a birth or a
 * date of birth is never a due date. Confidence starts at a stated base, rises when the word comes before the date, falls
 * for a date read in an ambiguous order and for a later page, and a candidate below [MIN_CONFIDENCE] is dropped.
 *
 * The line and its boxes are built here, the same way [app.openscanner.core.domain.extract.MetadataExtractor] builds them,
 * because that builder is private to it.
 */
object DueDateFinder {
    /** The least confidence a due date needs to be suggested. */
    const val MIN_CONFIDENCE: Float = 0.5f

    private const val KEYWORD_BASE = 0.7f
    private const val WORD_BEFORE_DATE = 0.1f
    private const val AMBIGUOUS_ORDER = -0.2f
    private const val LATER_PAGE = -0.05f

    /** The kinds in the order a line is tested: an expiry word wins over "due", which some expiries also carry. */
    private val PRIORITY = listOf(DueKind.EXPIRY, DueKind.APPOINTMENT, DueKind.RENEWAL, DueKind.DUE)

    /** Every candidate across [pages], one per kind and date (the most confident reading of it), in date order. */
    fun find(pages: List<ExtractionPage>, locale: Locale, today: LocalDate): List<DueCandidate> {
        val best = LinkedHashMap<Pair<DueKind, LocalDate>, DueCandidate>()
        for (page in pages.sortedBy { it.pageIndex }) {
            for (line in linesOf(page)) {
                if (BIRTH.containsMatchIn(line.text)) continue
                val dates = DateParser.find(line.text, locale, today)
                for ((index, found) in dates.withIndex()) {
                    val (kind, keywordAt) = kindOf(line.text, dates, index) ?: continue
                    val box = line.boxOf(found.start, found.end) ?: continue
                    val parsed = DateParser.parseWhole(found.literal, locale, today) == found.date
                    if (!parsed || !Grounding.literalAt(page.text, box, found.literal)) continue
                    var confidence = KEYWORD_BASE
                    if (keywordAt < found.start) confidence += WORD_BEFORE_DATE
                    if (found.ambiguous) confidence += AMBIGUOUS_ORDER
                    if (page.pageIndex > 0) confidence += LATER_PAGE
                    if (confidence < MIN_CONFIDENCE) continue
                    val candidate = DueCandidate(
                        kind = kind,
                        date = found.date,
                        pageIndex = page.pageIndex,
                        literal = found.literal,
                        confidence = confidence.coerceIn(0f, 1f),
                    )
                    val key = kind to found.date
                    val previous = best[key]
                    if (previous == null || candidate.confidence > previous.confidence) best[key] = candidate
                }
            }
        }
        return best.values.sortedWith(compareBy<DueCandidate>({ it.date }, { it.kind.ordinal }))
    }

    /** The kind a text names and where its word starts, or null when the text names none. */
    private fun kindOf(text: String): Pair<DueKind, Int>? {
        for (kind in PRIORITY) {
            val match = PATTERNS.getValue(kind).find(text) ?: continue
            return kind to match.range.first
        }
        return null
    }

    /**
     * The kind of the date at [index] of a line, and where its word starts. A word belongs to the date it is written beside: the words
     * before the date, from the previous date on (`Invoice date 05.10.2026 Due date 04.11.2026`, where `Due` is the second date's), and
     * failing that, the words after it when it is the line's last date (`04.11.2026 (due)`). A date with neither is not a due date:
     * the line's other date must not lend it its word.
     */
    private fun kindOf(text: String, dates: List<DateParser.Found>, index: Int): Pair<DueKind, Int>? {
        val date = dates[index]
        val from = dates.getOrNull(index - 1)?.end ?: 0
        kindOf(text.substring(from, date.start))?.let { (kind, at) -> return kind to from + at }
        if (index == dates.lastIndex) {
            kindOf(text.substring(date.end))?.let { (kind, at) -> return kind to date.end + at }
        }
        return null
    }

    private val PATTERNS: Map<DueKind, Regex> = mapOf(
        DueKind.EXPIRY to Regex(
            """(?iu)(?<!\p{L})(expir\w*|valid\s+(?:until|till|to|through)|good\s+until|gültig\s+bis|gueltig\s+bis|ablauf\w*|""" +
                """läuft\s+ab|valable\s+jusqu\w*|válido\s+hasta|valido\s+hasta|scade|geldig\s+tot|ważny\s+do|vence\s+el)(?!\p{L})""",
        ),
        DueKind.APPOINTMENT to Regex(
            """(?iu)(?<!\p{L})(appointment|termin|rendez-?vous|cita|appuntamento|afspraak|reservation|reservierung|booking|""" +
                """your\s+visit)(?!\p{L})""",
        ),
        DueKind.RENEWAL to Regex(
            """(?iu)(?<!\p{L})(renew\w*|verlängerung|verlaengerung|erneuerung|renouvellement|renovación|renovacion|rinnovo|""" +
                """prolong\w*)(?!\p{L})""",
        ),
        DueKind.DUE to Regex(
            """(?iu)(?<!\p{L})(due|payable|pay\s+by|paid\s+by|deadline|respond\s+by|fällig|faellig|zahlbar|échéance|echeance|""" +
                """vencimiento|vencimento|vervaldatum)(?!\p{L})""",
        ),
    )

    private val BIRTH = Regex("""(?iu)(?<!\p{L})(birth|born|geboren|geburt|naissance|nacimiento|nascita|dob)(?!\p{L})""")
}
