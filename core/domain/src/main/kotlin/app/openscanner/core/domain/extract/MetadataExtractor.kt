// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.model.TextTrust
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import java.time.LocalDate
import java.util.EnumMap
import java.util.Locale

/** The three things read from a document's text (FR-AI-004). */
enum class MetadataField { DATE, ISSUER, TITLE }

/** One page's recognised text, with the page it belongs to. */
class ExtractionPage(
    val pageId: String,
    val pageIndex: Int,
    val text: OcrPageResult,
)

/**
 * A value read from the text, with where it was read and how sure the reader was (FR-AI-004).
 *
 * A value only exists here once it has passed [Grounding]: the text it was read from is on the page inside [box], and the
 * value can be made from that text.
 */
data class ExtractedField(
    val field: MetadataField,
    /** The value: an ISO date for [MetadataField.DATE], the text itself for the others. */
    val value: String,
    /** 0 to 1. Below [MetadataExtractor.MIN_CONFIDENCE] a value is not kept. */
    val confidence: Float,
    val pageId: String,
    val pageIndex: Int,
    val box: PageBox,
    /** The text on the page the value was read from, as written. */
    val literal: String,
)

/**
 * What a document's text gave: the kept values, one per field, how many candidates failed grounding, and the first line of
 * the first page for `{firstline}`.
 */
data class Extraction(
    val fields: Map<MetadataField, ExtractedField>,
    val ungrounded: Int,
    val firstLine: String?,
) {
    /** The document date, when one was kept. */
    val date: LocalDate? get() = fields[MetadataField.DATE]?.let { LocalDate.parse(it.value) }
    val issuer: String? get() = fields[MetadataField.ISSUER]?.value
    val title: String? get() = fields[MetadataField.TITLE]?.value
}

/**
 * The text of [line], its words joined by one space, when the recogniser was sure of it; null when it was not (A3-004, round 3).
 *
 * The words judged are those of [TextTrust.MIN_LETTERS] letters or more (a short word such as "a" or "of" is read less surely and
 * says little). The line needs at least one, each of them at [TextTrust.WORD_MIN_CONFIDENCE] or more, and their mean at
 * [TextTrust.LINE_MIN_MEAN_CONFIDENCE] or more. The extractor's `{firstline}` and the name taken from the first line
 * ([app.openscanner.core.domain.naming.NameQuality]) both use it, and the library's subtitle uses the same numbers.
 */
fun trustedLineText(line: OcrLine): String? {
    val words = line.words.filter { it.text.isNotBlank() }
    val judged = words.filter { word -> word.text.count(Char::isLetter) >= TextTrust.MIN_LETTERS }
    if (judged.isEmpty()) return null
    if (judged.any { it.confidence < TextTrust.WORD_MIN_CONFIDENCE }) return null
    val mean = judged.map { it.confidence.toDouble() }.average()
    if (mean + TextTrust.ROUNDING < TextTrust.LINE_MIN_MEAN_CONFIDENCE) return null
    return words.joinToString(" ") { it.text.trim() }.trim()
}

/**
 * Reads the date, the issuer and the title of a document from the text OCR recorded (M1 2.3-02, FR-AI-004).
 *
 * Every field is picked from candidates. A candidate is a place in the text that looks like the field, and it gets a
 * confidence from simple, stated rules: a label that names the field, the position on the page, the size of the letters for an
 * issuer, a company suffix, and an email or web address for an issuer that is only written there. A candidate that is not
 * grounded is dropped and counted, and the best remaining candidate of a field is kept only if its confidence is at least
 * [MIN_CONFIDENCE]. Nothing is kept that the text does not carry, and nothing a reader is unsure of is shown as sure.
 */
object MetadataExtractor {
    /** The least confidence a value needs to be kept (and so to name a document). */
    const val MIN_CONFIDENCE: Float = 0.5f

    fun extract(pages: List<ExtractionPage>, locale: Locale, today: LocalDate): Extraction {
        val ordered = pages.sortedBy { it.pageIndex }
        val lines = ordered.flatMap { linesOf(it) }
        val collector = Collector()
        val firstPageIndex = ordered.firstOrNull()?.pageIndex
        dates(lines, locale, today, collector)
        issuers(lines.filter { it.page.pageIndex == firstPageIndex }, collector)
        titles(lines, locale, today, collector)
        val kept = MetadataField.entries.mapNotNull { field ->
            collector.offered[field]
                ?.filter { it.confidence >= MIN_CONFIDENCE }
                ?.maxByOrNull { it.confidence }
                ?.let { field to it }
        }.toMap()
        // The first line of the first page that the recogniser was sure of (A3-004): an unsure line is a guess, and the
        // library showed "tha Kaa Amaha fuion" under a name.
        val firstLine = ordered.firstOrNull()?.text?.lines?.firstNotNullOfOrNull { trustedLineText(it) }?.take(MAX_FIRST_LINE)
        return Extraction(kept, collector.ungrounded, firstLine)
    }

    // ------------------------------------------------------------------ the lines and their boxes

    /** A line of the page's text, the words of it as they are joined into [text], and where each word sits. */
    private class Line(
        val page: ExtractionPage,
        val text: String,
        val top: Float,
        val bottom: Float,
        val spans: List<Span>,
    ) {
        val height: Float get() = bottom - top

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

    private class Span(val start: Int, val end: Int, val box: PageBox)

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
        Line(
            page = page,
            text = text.toString(),
            top = spans.minOf { it.box.top },
            bottom = spans.maxOf { it.box.bottom },
            spans = spans,
        )
    }

    // ------------------------------------------------------------------ the candidates

    /** Every candidate offered, by field, and how many failed grounding. */
    private class Collector {
        val offered = EnumMap<MetadataField, MutableList<ExtractedField>>(MetadataField::class.java)
        var ungrounded: Int = 0

        /**
         * Offers a candidate. It is kept as a candidate only when it is grounded: [derived] says the value can be made from
         * [literal], and [literal] must be written on the page inside [box].
         */
        fun offer(
            field: MetadataField,
            value: String,
            confidence: Float,
            page: ExtractionPage,
            box: PageBox,
            literal: String,
            derived: Boolean = true,
        ): Boolean {
            val grounded = derived && Grounding.literalAt(page.text, box, literal)
            if (!grounded) {
                ungrounded++
                return false
            }
            val candidate = ExtractedField(
                field = field,
                value = value,
                confidence = confidence.coerceIn(0f, 1f),
                pageId = page.pageId,
                pageIndex = page.pageIndex,
                box = box,
                literal = literal,
            )
            offered.getOrPut(field) { ArrayList() } += candidate
            return true
        }

        fun offeredValues(field: MetadataField): List<ExtractedField> = offered[field].orEmpty()
    }

    // ------------------------------------------------------------------ date

    private const val BASE_DATE = 0.6f
    private const val MAX_FIRST_LINE = 80

    private fun dates(lines: List<Line>, locale: Locale, today: LocalDate, collector: Collector) {
        for (line in lines) {
            val found = DateParser.find(line.text, locale, today)
            found.forEachIndexed { index, date ->
                val box = line.boxOf(date.start, date.end) ?: return@forEachIndexed
                val literal = date.literal
                val label = labelOf(line.text, found.map { it.start to it.end }, index)
                var confidence = BASE_DATE
                if (POSITIVE_DATE.containsMatchIn(label)) confidence += 0.25f
                // A due date, an expiry, a birth date or a period is a real date that is not the document's: it is kept out of
                // the running by a confidence below the threshold, so it can never be the one that names the document.
                if (NEGATIVE_DATE.containsMatchIn(label)) confidence = minOf(confidence, NOT_THIS_DATE)
                if (line.top < TOP_THIRD) confidence += 0.05f
                if (line.page.pageIndex > 0) confidence -= 0.05f
                if (date.ambiguous) confidence -= 0.15f
                val parsed = DateParser.parseWhole(literal, locale, today) == date.date
                collector.offer(
                    field = MetadataField.DATE,
                    value = date.date.toString(),
                    confidence = confidence,
                    page = line.page,
                    box = box,
                    literal = literal,
                    derived = parsed,
                )
            }
        }
    }

    /**
     * The words that say what the date at [index] of a line is: the text since the previous date, as in `Invoice date: 05.10.2026
     * Due date: 04.11.2026`, where each date has its own label; failing that, the text up to the next date (`04.11.2026 (due)`);
     * failing that, the whole line, so a `Period: 01.02. - 28.02.2026` still says what its second date is.
     */
    private fun labelOf(text: String, dates: List<Pair<Int, Int>>, index: Int): String {
        val before = text.substring(dates.getOrNull(index - 1)?.second ?: 0, dates[index].first)
        if (POSITIVE_DATE.containsMatchIn(before) || NEGATIVE_DATE.containsMatchIn(before)) return before
        val after = text.substring(dates[index].second, dates.getOrNull(index + 1)?.first ?: text.length)
        if (POSITIVE_DATE.containsMatchIn(after) || NEGATIVE_DATE.containsMatchIn(after)) return after
        return text
    }

    // ------------------------------------------------------------------ issuer

    private const val TOP_THIRD = 0.4f
    private const val NOT_THIS_DATE = 0.3f

    /** The most words an issuer's name has; a line of prose with a company word in it is not a letterhead. */
    private const val MAX_ISSUER_WORDS = 6

    /** [firstPage] is the lines of the first page only: the letterhead is what the first page says about its sender. */
    private fun issuers(firstPage: List<Line>, collector: Collector) {
        if (firstPage.isEmpty()) return
        val heights = firstPage.map { it.height }.sorted()
        val typical = heights[heights.size / 2]
        // The letterhead: the lines at the top of the first page, whose company word or large letters name the sender.
        for (line in firstPage) {
            if (line.top >= TOP_THIRD) continue
            // A line that leads with the kind of document is its title, not its sender: `Invoice 7781` is never the issuer, but
            // `Evergreen Insurance plc` is, because its kind word is not where the line starts. A company whose own name leads with a
            // kind word (`Insurance Partners Ltd`) is a sender too: its company suffix says so.
            if (ISSUER_REJECT.containsMatchIn(line.text)) continue
            if (KIND_LEADS.containsMatchIn(line.text) && !COMPANY_SUFFIX.containsMatchIn(line.text)) continue
            if (line.text.count(Char::isDigit) >= 3) continue
            val (start, end) = trimmedRange(line.text) ?: continue
            val name = line.text.substring(start, end)
            if (name.split(' ').size > MAX_ISSUER_WORDS) continue
            val box = line.boxOf(start, end) ?: continue
            if (COMPANY_SUFFIX.containsMatchIn(name)) {
                val confidence = if (line.top < TOP_QUARTER) 0.8f else 0.7f
                collector.offer(MetadataField.ISSUER, name, confidence, line.page, box, name)
            } else if (line.top < TOP_QUARTER && line.height >= typical * LARGE_LETTERS && name.count(Char::isLetter) >= 3) {
                collector.offer(MetadataField.ISSUER, name, 0.6f, line.page, box, name)
            }
        }
        // An address near the top names its owner. It agrees with a letterhead line when both say the same name, and on its
        // own it is a weaker reading. A generic provider's address (a personal mail account) names nobody.
        for (line in firstPage) {
            if (line.top >= TOP_HALF) continue
            EMAIL.findAllIn(line.text).forEach { match ->
                domainCandidate(match.groupValues[1], line, match.range.first, match.range.last + 1, collector)
            }
            URL.findAllIn(line.text).forEach { match ->
                domainCandidate(match.groupValues[1], line, match.range.first, match.range.last + 1, collector)
            }
        }
    }

    private fun domainCandidate(domain: String, line: Line, start: Int, end: Int, collector: Collector) {
        val label = secondLevelLabel(domain) ?: return
        if (label in GENERIC_PROVIDERS) return
        val name = displayName(label)
        val box = line.boxOf(start, end) ?: return
        val literal = line.text.substring(start, end)
        // A letterhead that already says the name is the better value (it is the whole name, as written), so the address
        // adds nothing; the address is only offered when nothing on the page names the sender.
        val named = collector.offeredValues(MetadataField.ISSUER).any { Grounding.key(it.value).contains(Grounding.key(name)) }
        if (named) return
        collector.offer(
            field = MetadataField.ISSUER,
            value = name,
            confidence = DOMAIN_ONLY,
            page = line.page,
            box = box,
            literal = literal,
            derived = Grounding.derivedFrom(name, literal),
        )
    }

    /** The name a domain is known by: `acme` in `mail.acme.co.uk`, and `acme` again for `www.acme.com`. */
    private fun secondLevelLabel(domain: String): String? {
        val parts = domain.lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val label = if (parts.size >= 3 && parts[parts.size - 2] in SECOND_LEVEL_SUFFIXES) {
            parts[parts.size - 3]
        } else {
            parts[parts.size - 2]
        }
        return label.takeIf { it.length >= 2 }
    }

    private fun displayName(label: String): String = label.split('-', '_')
        .filter { it.isNotBlank() }
        .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase(Locale.ROOT) } }

    // ------------------------------------------------------------------ title

    private fun titles(lines: List<Line>, locale: Locale, today: LocalDate, collector: Collector) {
        for (line in lines) {
            if (line.page.pageIndex > 0) continue
            // A line the person wrote as a subject: `Subject: Lease renewal`, `Betreff: Kündigung`. The label says it is the title,
            // and the value is the text after the label, which ends where the line's text does.
            LABELLED_TITLE.find(line.text)?.groups?.get(1)?.let { group ->
                val end = line.text.trimEnd().length
                val start = end - group.value.length
                val box = line.boxOf(start, end)
                if (box != null) collector.offer(MetadataField.TITLE, group.value, 0.8f, line.page, box, group.value)
            }
            if (line.top >= TOP_THIRD || LABEL_LINE.containsMatchIn(line.text)) continue
            if (DateParser.find(line.text, locale, today).isNotEmpty()) continue
            if (line.text.length > MAX_TITLE_LENGTH || !DOCUMENT_KIND.containsMatchIn(line.text)) continue
            val (start, end) = trimmedRange(line.text) ?: continue
            val value = line.text.substring(start, end)
            val box = line.boxOf(start, end) ?: continue
            collector.offer(MetadataField.TITLE, value, 0.6f, line.page, box, value)
        }
    }

    // ------------------------------------------------------------------ shared helpers

    /** The first and last letter or digit of [text], as a range; null when there is none. */
    private fun trimmedRange(text: String): Pair<Int, Int>? {
        val first = text.indexOfFirst { it.isLetterOrDigit() }
        if (first < 0) return null
        val last = text.indexOfLast { it.isLetterOrDigit() }
        return first to last + 1
    }

    private const val TOP_QUARTER = 0.25f
    private const val TOP_HALF = 0.6f
    private const val LARGE_LETTERS = 1.3f
    private const val DOMAIN_ONLY = 0.6f
    private const val MAX_TITLE_LENGTH = 80

    private val POSITIVE_DATE = Regex(
        """(?iu)(?<!\p{L})(date|datum|dated|issued|issue|fecha|data|émis|emis|emitido|emesso|uitgegeven|ausgestellt|erstellt|printed|rechnungsdatum|factuurdatum)(?!\p{L})""",
    )
    private val NEGATIVE_DATE = Regex(
        """(?iu)(?<!\p{L})(due|fällig|faellig|échéance|echeance|vencimiento|vence|scadenza|expir\w*|valid|valable|jusqu\w*|gültig|gueltig|birth|born|geboren|geburt|naissance|né|née|nacimiento|nascita|dob|until|bis|period|zeitraum|période|periodo|from|von|to|läuft)(?!\p{L})""",
    )

    /** Words that say a line is a party, a total or a label, not the sender's name. */
    private val ISSUER_REJECT = Regex(
        """(?iu)(?<!\p{L})(invoice|rechnung|receipt|quittung|statement|kontoauszug|bill|total|amount|date|datum|page|seite|customer|kunde|bill to|ship to|tel|telefon|phone|fax|iban|vat|mwst|tax|steuer|subtotal|summary|dear|sehr geehrte|subject|betreff|description|qty|facture|factura|fattura|number|nummer|nr)(?!\p{L})|@|https?://|www\.""",
    )

    /** Lines that name a person being written to or a money amount: never the title. */
    private val LABEL_LINE = Regex(
        """(?iu)(?<!\p{L})(bill to|ship to|customer|kunde|recipient|empfänger|dear|sehr geehrte|tel|fax|iban|vat|total|amount|to:)(?!\p{L})""",
    )

    /** Company suffixes: the long ones in any case, the short ones only in capitals, which is how they are written. */
    private val COMPANY_SUFFIX = Regex(
        """(?<!\p{L})(?iu:ltd|limited|llc|inc|gmbh|plc|pty|pvt|pte|llp|corp|corporation|sarl|s\.a\.r\.l|sas|spa|s\.p\.a|srl|s\.r\.l|ltda|sdn bhd|b\.v|s\.a|s\.l)(?!\p{L})|(?<!\p{L})(?-i:AG|KG|OHG|UG|SA|SL|BV|NV|AB|OY|AS|SRL)(?!\p{L})""",
    )

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@((?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,})""")
    private val URL = Regex("""(?iu)(?:https?://|www\.)((?:[a-z0-9-]+\.)+[a-z]{2,})(?:/\S*)?""")

    private val SECOND_LEVEL_SUFFIXES = setOf("co", "com", "org", "net", "gov", "ac", "edu")

    /** Providers that many people use for their own mail: their domain names no one. */
    private val GENERIC_PROVIDERS = setOf(
        "gmail", "outlook", "hotmail", "yahoo", "icloud", "gmx", "web", "protonmail", "aol", "live", "msn", "mail",
        "email", "google", "example", "test", "freenet", "t-online", "orange", "free", "wanadoo", "laposte", "me",
    )

    /** A label that names a document's title: a subject line, in the languages the eval set covers. */
    private val LABELLED_TITLE = Regex(
        """^\s*(?iu:subject|betreff|objet|asunto|oggetto|onderwerp|assunto|re|title|titel|sujet|référence|reference)\s*[:.\-–]\s*(\S(?:.*\S)?)\s*$""",
    )

    /** The words a document's kind is named by, in the languages the eval set covers. */
    private const val KIND_WORDS: String =
        "invoice|rechnung|factuur|receipt|quittung|statement|kontoauszug|extracto|contract|vertrag|agreement|vereinbarung|" +
            "certificate|zertifikat|lease|mietvertrag|policy|police|letter|brief|bill|facture|factura|fattura|offer|angebot|" +
            "reminder|mahnung|warranty|garantie|ticket|bescheid|notice|bescheinigung|delivery note|lieferschein|bestellung|" +
            "versicherung|insurance|payslip|lohnabrechnung|passport|reisepass"

    /** A kind word anywhere in a line: it makes the line a title candidate. */
    private val DOCUMENT_KIND = Regex("""(?iu)(?<!\p{L})($KIND_WORDS)(?!\p{L})""")

    /** A kind word leading a line: the line is about the document, so it is not the sender's name. */
    private val KIND_LEADS = Regex("""(?iu)^\s*($KIND_WORDS)(?!\p{L})""")
}
