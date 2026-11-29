// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pii

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.domain.extract.MrzFinder
import app.openscanner.core.domain.proactive.EntityFinder
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.imaging.RedactRegion
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import java.time.LocalDate
import java.util.Locale

/**
 * The kinds of personal data the share-safe check looks for (FR-AI-018, FR-SND-018).
 *
 * The declaration order is the priority order: when two findings claim the same characters, the earlier kind wins. A
 * passport zone is the most certain thing on a page, and a date of birth is the least certain of the numbers, because a date is a
 * date. A postal address is last: it has no check digit, so any number the other kinds claim is theirs.
 */
enum class PiiKind {
    PASSPORT_ZONE,
    CARD_NUMBER,
    IBAN,
    AADHAAR,
    US_SSN,
    INDIAN_PAN,
    EMAIL,
    PHONE,
    DATE_OF_BIRTH,

    /**
     * A street address, or a postcode written the way one country writes it (A3-015). Found by its shape alone, with no check digit,
     * so it is offered for the person to keep or untick like every finding, and only the shapes that a reference number does not
     * share are taken: a street word after a house number, a British, Canadian or Dutch postcode, a US state and ZIP after a city,
     * and five or four digits before a town only on the line next to a street.
     */
    POSTAL_ADDRESS,
}

/**
 * One piece of personal data found on a page, and where it is.
 *
 * The value itself is not kept. [last4] is the last few characters of it, which is all a screen needs to tell two findings
 * apart, and all a log or a saved preset could ever hold. [regions] are fractions of the page, the same frame the
 * recogniser's boxes are in, so the masked copy paints over exactly the words that were read.
 */
data class PiiFinding(
    /** Stable within one scan of one document, so a screen can keep a person's choice about it. */
    val id: String,
    val pageIndex: Int,
    val kind: PiiKind,
    val last4: String,
    val regions: List<RedactRegion>,
    /**
     * True when the value is on the page but no box of it was read, so the masked copy cannot paint over it: [regions] then holds
     * only the boxes that were read (none for a value that has no box at all). The screen must say so; it is never hidden silently.
     */
    val unmaskable: Boolean = false,
)

/**
 * Finds personal data in recognised text and checks each candidate before it is reported (FR-AI-018).
 *
 * The recogniser gives words with boxes. A finding whose words have no box is still reported, flagged [PiiFinding.unmaskable]: a number the
 * masked copy cannot paint over is never dropped, it is shown as being in the copy. Every kind is accepted only when its published check passes
 * (see [PiiValidators]); a bare pattern never reports. Passport zones are found by their check digits, through [MrzFinder]. The one
 * exception is [PiiKind.POSTAL_ADDRESS], which has no check to pass: only shapes a reference number does not share are taken, it
 * loses every overlap to the other kinds, and, like every finding, it is a mask the person can untick (A3-015).
 */
object PiiDetector {
    /** Padding around a located word, as a fraction of the page, so the black box covers the ink's edges. */
    private const val PAD_X = 0.006f
    private const val PAD_Y = 0.008f

    private const val MIN_ZONE_FILLER = 3
    private const val MIN_ZONE_LINES = 2
    private const val MAX_CARD_DIGITS = 19
    private const val MAX_IBAN_WORDS = 12
    private const val MIN_IBAN_LENGTH = 15
    private const val MAX_IBAN_LENGTH = 34
    private const val AADHAAR_DIGITS = 12

    private val EMAIL = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9\\-]+(?:\\.[A-Za-z0-9\\-]+)+")
    private val PHONE = Regex("(?<![A-Za-z0-9+])\\+?\\(?\\d[\\d ().\\-]{5,20}\\d(?![A-Za-z0-9])")
    private val GROUPED_PHONE = Regex("\\(\\d{3}\\)\\s?\\d{3}[-. ]\\d{4}|\\d{3}[-. ]\\d{3}[-. ]\\d{4}|\\d{5}[ -]\\d{5}")
    private val PHONE_WORD = Regex("\\b(tel|telephone|phone|mobile|mob|fax|whatsapp|contact|cell)\\b", RegexOption.IGNORE_CASE)
    /** A run of digits in day, month, year or year, month, day order: a date, which a phone label beside it does not make a number. */
    private val DATE_SHAPED = Regex("\\d{1,2}[.\\-]\\d{1,2}[.\\-]\\d{2,4}|\\d{4}[.\\-]\\d{1,2}[.\\-]\\d{1,2}")
    private val SSN = Regex("(?<![\\d-])\\d{3}-\\d{2}-\\d{4}(?![\\d-])")
    private val PAN = Regex("(?<![A-Za-z0-9])[A-Z]{5}\\d{4}[A-Z](?![A-Za-z0-9])")
    private val IBAN_HEAD = Regex("[A-Z]{2}\\d{2}")
    private val ALNUM_UPPER = Regex("[A-Z0-9]+")
    private val DOB_KEYWORD = Regex(
        "\\b(date of birth|birth ?date|dob|d\\.o\\.b|geburtsdatum|fecha de nacimiento|date de naissance|data di nascita)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val AADHAAR_WORDS = Regex("\\b(aadhaar|aadhar|uidai)\\b", RegexOption.IGNORE_CASE)
    private val DMY_OR_MDY = Regex("(?<!\\d)(\\d{1,2})([/.\\-])(\\d{1,2})\\2(\\d{4})(?!\\d)")
    private val YMD = Regex("(?<!\\d)(\\d{4})([/.\\-])(\\d{1,2})\\2(\\d{1,2})(?!\\d)")
    // Letters, not only A-Z: the month of a German, French or Portuguese date carries umlauts and accents (`März`, `février`).
    private val DAY_MONTH_YEAR = Regex("(?<![\\p{L}\\d])(\\d{1,2})\\.?\\s+(\\p{L}{3,12})\\.?,?\\s+(\\d{4})(?!\\d)")
    private val MONTH_DAY_YEAR = Regex("(?<![\\p{L}\\d])(\\p{L}{3,12})\\.?\\s+(\\d{1,2}),?\\s+(\\d{4})(?!\\d)")
    // Postcodes by country, each a shape a reference number does not have. Upper case as the post office writes them.

    /** A British postcode in its written form, outward and inward parts with their space (`SW1A 1AA`, `M1 1AE`). */
    private val UK_POSTCODE = Regex("""(?<![A-Za-z0-9])(?:GIR 0AA|[A-PR-UWYZ][A-HK-Y]?\d[A-Z\d]? \d[ABD-HJLNP-UW-Z]{2})(?![A-Za-z0-9])""")

    /** A Canadian postal code, with its space (`K1A 0B1`): letters D, F, I, O, Q and U are never used. */
    private val CA_POSTCODE = Regex("""(?<![A-Za-z0-9])[ABCEGHJ-NPRSTVXY]\d[ABCEGHJ-NPRSTV-Z] \d[ABCEGHJ-NPRSTV-Z]\d(?![A-Za-z0-9])""")

    /**
     * A US city, its state and its ZIP code (`Springfield, IL 62701`, `Austin, TX 78701-1234`). The comma is required: `ID 12345` on its
     * own is an identity number as often as it is Idaho.
     */
    private val US_CITY_STATE_ZIP = Regex(
        """(?<![\p{L}\d])\p{Lu}[\p{L}.'\-]*(?: \p{Lu}[\p{L}.'\-]*){0,2}, """ +
            """(?:AL|AK|AZ|AR|CA|CO|CT|DE|DC|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|""" +
            """PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY) \d{5}(?:-\d{4})?(?!\d)""",
    )

    /** A Dutch postcode and its town (`1012 AB Amsterdam`): four digits, two capitals, and the town, which a reference does not have. */
    private val NL_POSTCODE = Regex("""(?<![\p{L}\d])[1-9]\d{3} ?(?!SA|SD|SS)[A-Z]{2} \p{Lu}\p{Ll}+""")

    /**
     * Five or four digits and a town (`10115 Berlin`, `75008 Paris`, `1010 Wien`): the form most of Europe uses, and also the form of
     * `2024 Annual`, so it is taken only on a line next to a street.
     */
    private val TOWN_POSTCODE = Regex("""(?<![\p{L}\d])\d{4,5} \p{Lu}\p{Ll}+(?:[ \-]\p{Lu}\p{Ll}+)?""")

    private val MONTH_NAMES = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )

    /**
     * Every validated finding on [page], numbered in reading order from [pageIndex].
     *
     * @param today the date a birth date may not be after; a parameter so a test does not depend on the day it runs.
     */
    fun detect(pageIndex: Int, page: OcrPageResult, today: LocalDate = LocalDate.now()): List<PiiFinding> {
        val findings = ArrayList<PiiFinding>()
        val zoneLines = passportZone(page, findings, pageIndex)
        // One check digit cannot tell an Aadhaar number from a reference number, so the card's own wording has to be on the page.
        val aadhaarContext = AADHAAR_WORDS.containsMatchIn(page.text)
        // The lines that hold a street, so a town and its postcode on the line next to one is read as the rest of the address.
        val streetLines = page.lines.indices.filterTo(HashSet()) { EntityFinder.STREET.containsMatchIn(page.lines[it].text) }
        page.lines.forEachIndexed { lineIndex, line ->
            if (lineIndex in zoneLines) return@forEachIndexed
            val text = LineText(line.words)
            // On an ID card the label and the date are often on separate lines, so a label on the line above or below counts too.
            val labelNear = (lineIndex - 1..lineIndex + 1).any { index ->
                page.lines.getOrNull(index)?.let { DOB_KEYWORD.containsMatchIn(it.text) } == true
            }
            val streetNear = (lineIndex - 1..lineIndex + 1).any { it in streetLines }
            resolve(spansOf(text, today, aadhaarContext, labelNear, streetNear)).forEach { span ->
                val region = regionOf(text, span)
                findings += PiiFinding(
                    id = "$pageIndex-${findings.size}",
                    pageIndex = pageIndex,
                    kind = span.kind,
                    last4 = span.last4,
                    regions = listOfNotNull(region),
                    unmaskable = region == null,
                )
            }
        }
        return findings
    }

    /**
     * Adds the passport zone to [findings] when its check digits all match, and returns the line numbers it used.
     *
     * A zone with a wrong check digit is a misread, not a passport, so it is not reported as one: its lines are then
     * searched like any other text.
     */
    private fun passportZone(page: OcrPageResult, findings: MutableList<PiiFinding>, pageIndex: Int): Set<Int> {
        val lineIndexes = page.lines.indices.filter { index ->
            page.lines[index].text.count { it == '<' } >= MIN_ZONE_FILLER
        }
        if (lineIndexes.size < MIN_ZONE_LINES) return emptySet()
        val zone = MrzFinder.find(page.lines) ?: return emptySet()
        if (!zone.allValid) return emptySet()
        // A line the recogniser gave no box for cannot be painted over: the zone is still reported, flagged unmaskable, with the boxes
        // that were read. Its lines are not searched again, so nothing of the zone is reported twice.
        val regions = lineIndexes.mapNotNull { regionOfWords(page.lines[it].words) }
        findings += PiiFinding(
            id = "$pageIndex-${findings.size}",
            pageIndex = pageIndex,
            kind = PiiKind.PASSPORT_ZONE,
            last4 = zone.documentNumber.filter { it.isLetterOrDigit() }.takeLast(4),
            regions = regions,
            unmaskable = regions.size < lineIndexes.size,
        )
        return lineIndexes.toSet()
    }

    /** One candidate: a stretch of a line's text, the kind it is, and the last characters of its value. */
    private class Span(val kind: PiiKind, val start: Int, val end: Int, val last4: String)

    /** A line's words joined by single spaces, with where each word starts and ends in that text. */
    private class LineText(val words: List<OcrWord>) {
        val starts = IntArray(words.size)
        val ends = IntArray(words.size)
        val text: String

        init {
            val builder = StringBuilder()
            words.forEachIndexed { index, word ->
                if (index > 0) builder.append(' ')
                starts[index] = builder.length
                builder.append(word.text)
                ends[index] = builder.length
            }
            text = builder.toString()
        }

        /** The word indexes that a character range touches, or an empty range. */
        fun wordsIn(start: Int, end: Int): IntRange {
            val first = words.indices.firstOrNull { ends[it] > start } ?: return IntRange.EMPTY
            val last = words.indices.reversed().firstOrNull { starts[it] < end } ?: return IntRange.EMPTY
            return if (first <= last) first..last else IntRange.EMPTY
        }
    }

    private fun spansOf(
        line: LineText,
        today: LocalDate,
        aadhaarContext: Boolean,
        labelNear: Boolean,
        streetNear: Boolean,
    ): List<Span> = buildList {
        addAll(emailSpans(line))
        addAll(phoneSpans(line))
        addAll(ssnSpans(line))
        addAll(panSpans(line))
        addAll(cardSpans(line))
        addAll(ibanSpans(line))
        if (aadhaarContext) addAll(aadhaarSpans(line))
        addAll(birthDateSpans(line, today, labelNear))
        addAll(addressSpans(line, streetNear))
    }

    /**
     * The parts of a postal address on one line (A3-015): a street with its number, and a postcode in a shape only a postcode has. A
     * town after five or four digits is taken only when [streetNear] says a street is on this line or the next.
     */
    private fun addressSpans(line: LineText, streetNear: Boolean): List<Span> {
        val patterns = buildList {
            add(EntityFinder.STREET)
            add(UK_POSTCODE)
            add(CA_POSTCODE)
            add(US_CITY_STATE_ZIP)
            add(NL_POSTCODE)
            if (streetNear) add(TOWN_POSTCODE)
        }
        return patterns.flatMap { pattern ->
            pattern.findAllIn(line.text).map { match ->
                val shown = match.value.trimEnd()
                Span(PiiKind.POSTAL_ADDRESS, match.range.first, match.range.first + shown.length, last4 = "")
            }.toList()
        }
    }

    /** Keeps the highest-priority span wherever spans overlap, so one number is reported once. */
    private fun resolve(spans: List<Span>): List<Span> {
        val accepted = ArrayList<Span>()
        spans.sortedWith(compareBy<Span>({ it.kind.ordinal }, { it.start })).forEach { span ->
            if (accepted.none { it.start < span.end && span.start < it.end }) accepted += span
        }
        return accepted
    }

    private fun regionOf(line: LineText, span: Span): RedactRegion? {
        val range = line.wordsIn(span.start, span.end)
        if (range.isEmpty()) return null
        return regionOfWords(line.words.subList(range.first, range.last + 1))
    }

    /** The box around [words], padded, or null when any of them has no usable box: a part that cannot be painted is not offered. */
    private fun regionOfWords(words: List<OcrWord>): RedactRegion? {
        if (words.isEmpty() || words.any { !it.hasUsableBox }) return null
        val boxes = words.map { it.bounds }
        val region = RedactRegion(
            left = (boxes.minOf { it[0] } - PAD_X).coerceIn(0f, 1f),
            top = (boxes.minOf { it[1] } - PAD_Y).coerceIn(0f, 1f),
            right = (boxes.maxOf { it[2] } + PAD_X).coerceIn(0f, 1f),
            bottom = (boxes.maxOf { it[3] } + PAD_Y).coerceIn(0f, 1f),
        )
        return region.takeIf { it.isValid }
    }

    private fun emailSpans(line: LineText): List<Span> = EMAIL.findAllIn(line.text)
        .filter { PiiValidators.email(it.value) }
        .map { Span(PiiKind.EMAIL, it.range.first, it.range.last + 1, last4 = "") }
        .toList()

    private fun phoneSpans(line: LineText): List<Span> {
        val keyword = PHONE_WORD.containsMatchIn(line.text)
        return PHONE.findAllIn(line.text).mapNotNull { match ->
            // A number that runs into a street address stops before the house number, which the address masks as its own finding. The
            // match is otherwise kept whole: masking a little more than the number is safe, masking less of it is not.
            val end = EntityFinder.cutBeforeStreet(line.text, match.range.first, match.range.last + 1)
            val value = line.text.substring(match.range.first, end).trimEnd()
            if (DATE_SHAPED.matches(value) || !phoneAccepted(value, keyword)) {
                null
            } else {
                Span(PiiKind.PHONE, match.range.first, match.range.first + value.length, last4 = digitsOf(value).takeLast(4))
            }
        }.toList()
    }

    /**
     * A phone number is a run of digits with a plus sign, or a number the line calls a phone, or a number grouped the way
     * phone numbers are grouped. Any other run of ten digits is an order number until shown otherwise.
     */
    private fun phoneAccepted(value: String, keywordOnLine: Boolean): Boolean {
        val digits = digitsOf(value).length
        if (digits !in PiiValidators.MIN_PHONE_DIGITS..PiiValidators.MAX_PHONE_DIGITS) return false
        return value.startsWith('+') || keywordOnLine || GROUPED_PHONE.matches(value)
    }

    private fun ssnSpans(line: LineText): List<Span> = SSN.findAllIn(line.text)
        .filter { match ->
            val v = match.value
            PiiValidators.ussSsn(v.substring(0, 3), v.substring(4, 6), v.substring(7, 11))
        }
        .map { Span(PiiKind.US_SSN, it.range.first, it.range.last + 1, last4 = it.value.takeLast(4)) }
        .toList()

    private fun panSpans(line: LineText): List<Span> = PAN.findAllIn(line.text)
        .filter { PiiValidators.indianPan(it.value) }
        .map { Span(PiiKind.INDIAN_PAN, it.range.first, it.range.last + 1, last4 = it.value.takeLast(4)) }
        .toList()

    /**
     * A card number is a run of digit words (`4111 1111 1111 1111`, or one word) that passes Luhn and has a known
     * network's leading digits and length. The longest passing prefix of the run is taken, so a CVV written after the
     * number on the same line does not stop it being found.
     */
    private fun cardSpans(line: LineText): List<Span> {
        val words = line.words
        val spans = ArrayList<Span>()
        var i = 0
        while (i < words.size) {
            if (!isDigitToken(words[i].text)) {
                i++
                continue
            }
            val prefixes = ArrayList<Pair<Int, String>>()
            val collected = StringBuilder()
            var j = i
            while (j < words.size && isDigitToken(words[j].text)) {
                collected.append(digitsOf(words[j].text))
                if (collected.length > MAX_CARD_DIGITS) break
                prefixes += j to collected.toString()
                j++
            }
            var matched = false
            for ((end, digits) in prefixes.asReversed()) {
                if (PiiValidators.luhn(digits) && PiiValidators.cardNetworkPlausible(digits)) {
                    spans += Span(PiiKind.CARD_NUMBER, line.starts[i], line.ends[end], digits.takeLast(4))
                    i = end + 1
                    matched = true
                    break
                }
            }
            if (!matched) i++
        }
        return spans
    }

    /**
     * An IBAN is written as one word or in four-character groups, so the words after a country code and check digits are
     * joined and the first prefix that passes the registry length and mod 97 is the account number.
     */
    private fun ibanSpans(line: LineText): List<Span> {
        val words = line.words
        val spans = ArrayList<Span>()
        var i = 0
        while (i < words.size) {
            // The opening word has the country code and check digits, and it may be the whole number (`NL91ABNA...`), so the
            // first word is checked on its own as well as with the words after it.
            val head = words[i].text
            if (!ALNUM_UPPER.matches(head) || !IBAN_HEAD.matches(head.take(4))) {
                i++
                continue
            }
            var combined = ""
            var end = -1
            var j = i
            while (j < words.size && j < i + MAX_IBAN_WORDS) {
                if (j > i && !ALNUM_UPPER.matches(words[j].text)) break
                combined += words[j].text
                if (combined.length > MAX_IBAN_LENGTH) break
                if (combined.length >= MIN_IBAN_LENGTH && PiiValidators.iban(combined)) {
                    end = j
                    break
                }
                j++
            }
            if (end >= 0) {
                spans += Span(PiiKind.IBAN, line.starts[i], line.ends[end], combined.takeLast(4))
                i = end + 1
            } else {
                i++
            }
        }
        return spans
    }

    /**
     * An Aadhaar number is twelve digits, as one run of words that stands alone (not part of a longer number), whose
     * first digit is 2 to 9 and whose Verhoeff check digit matches. It is only looked for on a page that says Aadhaar or
     * UIDAI somewhere, because the card prints both, and a Verhoeff check alone passes one random number in ten.
     */
    private fun aadhaarSpans(line: LineText): List<Span> {
        val words = line.words
        val spans = ArrayList<Span>()
        var i = 0
        while (i < words.size) {
            val startsRun = isDigitToken(words[i].text) && (i == 0 || !isDigitToken(words[i - 1].text))
            if (!startsRun) {
                i++
                continue
            }
            var total = 0
            var hit = -1
            var j = i
            while (j < words.size && isDigitToken(words[j].text)) {
                total += digitsOf(words[j].text).length
                if (total >= AADHAAR_DIGITS) {
                    if (total == AADHAAR_DIGITS) hit = j
                    break
                }
                j++
            }
            val standsAlone = hit >= 0 && (hit == words.size - 1 || !isDigitToken(words[hit + 1].text))
            if (standsAlone) {
                val digits = (i..hit).joinToString("") { digitsOf(words[it].text) }
                if (digits.first() in '2'..'9' && PiiValidators.verhoeff(digits)) {
                    spans += Span(PiiKind.AADHAAR, line.starts[i], line.ends[hit], digits.takeLast(4))
                    i = hit + 1
                    continue
                }
            }
            i++
        }
        return spans
    }

    /**
     * A date on a line that says it is a birth date. The date must be a real calendar date, after 1899 and not in the
     * future. Without the words beside it, a date is left alone. [labelNear] is true when the words are on this line or
     * on a line next to it.
     */
    private fun birthDateSpans(line: LineText, today: LocalDate, labelNear: Boolean): List<Span> {
        if (!labelNear) return emptyList()
        val spans = ArrayList<Span>()
        DMY_OR_MDY.findAllIn(line.text).forEach { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[3].toInt()
            val year = m.groupValues[4].toInt()
            if (PiiValidators.plausibleBirthDate(year, b, a, today) ||
                PiiValidators.plausibleBirthDate(year, a, b, today)
            ) {
                spans += dateSpan(m)
            }
        }
        YMD.findAllIn(line.text).forEach { m ->
            val year = m.groupValues[1].toInt()
            val month = m.groupValues[3].toInt()
            val day = m.groupValues[4].toInt()
            if (PiiValidators.plausibleBirthDate(year, month, day, today)) spans += dateSpan(m)
        }
        DAY_MONTH_YEAR.findAllIn(line.text).forEach { m ->
            val day = m.groupValues[1].toInt()
            val month = monthOf(m.groupValues[2])
            val year = m.groupValues[3].toInt()
            if (month > 0 && PiiValidators.plausibleBirthDate(year, month, day, today)) spans += dateSpan(m)
        }
        MONTH_DAY_YEAR.findAllIn(line.text).forEach { m ->
            val month = monthOf(m.groupValues[1])
            val day = m.groupValues[2].toInt()
            val year = m.groupValues[3].toInt()
            if (month > 0 && PiiValidators.plausibleBirthDate(year, month, day, today)) spans += dateSpan(m)
        }
        return spans
    }

    private fun dateSpan(match: MatchResult) = Span(PiiKind.DATE_OF_BIRTH, match.range.first, match.range.last + 1, "")

    /**
     * The month number for a month name in the languages [DateParser] reads (`August`, `Aug`, `Sept`, `Oktober`, `février`),
     * or 0 when the word is not one. An English word that merely starts like a month (`Decision`) is not.
     */
    private fun monthOf(name: String): Int {
        val lower = name.lowercase(Locale.ROOT)
        val index = MONTH_NAMES.indexOfFirst { it == lower || (lower.length >= 3 && it.startsWith(lower)) }
        if (index >= 0) return index + 1
        return DateParser.monthNumber(lower)
    }

    private fun isDigitToken(text: String): Boolean =
        text.any { PiiValidators.isAsciiDigit(it) } && text.all { PiiValidators.isAsciiDigit(it) || it == '-' }

    private fun digitsOf(text: String): String = text.filter { PiiValidators.isAsciiDigit(it) }
}
