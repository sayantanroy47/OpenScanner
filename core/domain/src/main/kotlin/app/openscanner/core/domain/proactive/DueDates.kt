// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.Grounding
import app.openscanner.core.domain.extract.PageBox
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
                val (kind, keywordAt) = kindOf(line.text) ?: continue
                for (found in DateParser.find(line.text, locale, today)) {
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

    /** The kind a line names and where its word starts, or null when the line names none. */
    private fun kindOf(text: String): Pair<DueKind, Int>? {
        for (kind in PRIORITY) {
            val match = PATTERNS.getValue(kind).find(text) ?: continue
            return kind to match.range.first
        }
        return null
    }

    // ------------------------------------------------------------------ the lines and their boxes

    private class Span(val start: Int, val end: Int, val box: PageBox)

    private class Line(val page: ExtractionPage, val text: String, val spans: List<Span>) {
        /** The box that holds the words the range [start, end) of [text] touches, or null when none does. */
        fun boxOf(start: Int, end: Int): PageBox? {
            val hit = spans.filter { it.start < end && start < it.end }
            if (hit.isEmpty()) return null
            return PageBox(
                left = hit.minOf { it.box.left },
                top = hit.minOf { it.box.top },
                right = hit.maxOf { it.box.right },
                bottom = hit.maxOf { it.box.bottom },
            )
        }
    }

    private fun linesOf(page: ExtractionPage): List<Line> = page.text.lines.mapNotNull { ocrLine ->
        val words = ocrLine.words.filter { it.text.isNotBlank() && it.hasUsableBox }
        if (words.isEmpty()) return@mapNotNull null
        val text = StringBuilder()
        val spans = ArrayList<Span>(words.size)
        words.forEachIndexed { index, word ->
            if (index > 0) text.append(' ')
            val start = text.length
            text.append(word.text.trim())
            val b = word.bounds
            spans += Span(start, text.length, PageBox(b[0], b[1], b[2], b[3]))
        }
        Line(page, text.toString(), spans)
    }

    private val PATTERNS: Map<DueKind, Regex> = mapOf(
        DueKind.EXPIRY to Regex(
            """(?i)(?<!\p{L})(expir\w*|valid\s+(?:until|till|to|through)|good\s+until|gültig\s+bis|gueltig\s+bis|ablauf\w*|""" +
                """läuft\s+ab|valable\s+jusqu\w*|válido\s+hasta|valido\s+hasta|scade|geldig\s+tot|ważny\s+do|vence\s+el)(?!\p{L})""",
        ),
        DueKind.APPOINTMENT to Regex(
            """(?i)(?<!\p{L})(appointment|termin|rendez-?vous|cita|appuntamento|afspraak|reservation|reservierung|booking|""" +
                """your\s+visit)(?!\p{L})""",
        ),
        DueKind.RENEWAL to Regex(
            """(?i)(?<!\p{L})(renew\w*|verlängerung|verlaengerung|erneuerung|renouvellement|renovación|renovacion|rinnovo|""" +
                """prolong\w*)(?!\p{L})""",
        ),
        DueKind.DUE to Regex(
            """(?i)(?<!\p{L})(due|payable|pay\s+by|paid\s+by|deadline|respond\s+by|fällig|faellig|zahlbar|échéance|echeance|""" +
                """vencimiento|vencimento|vervaldatum)(?!\p{L})""",
        ),
    )

    private val BIRTH = Regex("""(?i)(?<!\p{L})(birth|born|geboren|geburt|naissance|nacimiento|nascita|dob)(?!\p{L})""")
}
