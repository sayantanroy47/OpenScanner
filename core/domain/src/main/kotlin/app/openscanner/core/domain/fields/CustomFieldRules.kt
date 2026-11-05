// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.fields

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.PageBox
import java.time.LocalDate
import java.util.Locale

/** The kind of value a custom field holds (FR-AI-007). Stored by name. */
enum class FieldKind { TEXT, NUMBER, DATE, MONEY, CHOICE }

/**
 * The rules a custom field's value must pass before it is kept (M6 6.1-05, FR-AI-007).
 *
 * A value is written in one canonical form, so a search and a sort agree with each other: a date is ISO `yyyy-MM-dd`, a number
 * uses a point for its decimals, money is `12.50 EUR` (or `12.50` without a currency), and a choice is the option as the person wrote
 * it in the field's list. A value that does not parse as its kind is refused rather than stored as text.
 */
object CustomFieldRules {
    const val MAX_TEXT: Int = 200

    /** The canonical form of [raw] as a [kind], or null when it does not parse as that kind. */
    fun normalise(kind: FieldKind, raw: String, choices: List<String> = emptyList()): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return when (kind) {
            FieldKind.TEXT -> text.take(MAX_TEXT)
            FieldKind.NUMBER -> number(text)
            FieldKind.DATE -> date(text)?.toString()
            FieldKind.MONEY -> money(text)
            FieldKind.CHOICE -> choices.firstOrNull { it.equals(text, ignoreCase = true) }
        }
    }

    /**
     * A number with one decimal separator, a point or a comma. A separator followed by exactly three digits is a thousands
     * separator instead, so `1,000` is 1000 and `1,5` is 1.5; `12 50` is not a number, and `1 250` is 1250.
     */
    private fun number(text: String): String? {
        val compact = ungroupSpaces(text)
        val negative = compact.startsWith("-")
        val digits = compact.removePrefix("-")
        val (whole, fraction, decimal) = splitDecimal(digits) ?: return null
        val wholeDigits = whole.filter { it.isDigit() }
        return (if (negative) "-" else "") + wholeDigits + if (decimal) ".$fraction" else ""
    }

    /**
     * Splits an unsigned amount at its decimal separator, which is the last point or comma when one or two digits follow it
     * (`1.234,50`, `12.5`) or when more than three do (`3,14159`). Any other separator is a thousands separator and stays in
     * the whole part, which must then be digits in groups of three at most (`12..50` is not an amount). Null when it is not one.
     */
    private fun splitDecimal(digits: String): Triple<String, String, Boolean>? {
        val separatorAt = digits.indexOfLast { it == '.' || it == ',' }
        val decimal = separatorAt >= 0 && digits.length - separatorAt - 1 != THOUSANDS_GROUP
        val whole = if (decimal) digits.substring(0, separatorAt) else digits
        val fraction = if (decimal) digits.substring(separatorAt + 1) else ""
        if (!WHOLE_AMOUNT.matches(whole)) return null
        if (decimal && (fraction.isEmpty() || !fraction.all { it.isDigit() })) return null
        return Triple(whole, fraction, decimal)
    }

    /** A space between digits is a thousands separator only when exactly three digits follow it, so `1 250` joins and `12 50` does not. */
    private fun ungroupSpaces(text: String): String = text.replace(SPACE_BEFORE_GROUP, "")

    private val SPACE_BEFORE_GROUP = Regex("""(?<=\d)\s(?=\d{3}(?!\d))""")
    private const val THOUSANDS_GROUP = 3

    private val DATE_PATTERNS: List<Regex> = listOf(
        Regex("""(\d{4})-(\d{1,2})-(\d{1,2})"""),
        Regex("""(\d{1,2})\.(\d{1,2})\.(\d{4})"""),
        Regex("""(\d{1,2})/(\d{1,2})/(\d{4})"""),
        Regex("""(\d{1,2})-(\d{1,2})-(\d{4})"""),
    )

    /**
     * A calendar date in one of the forms the app reads: ISO, day.month.year, day/month/year, day-month-year. Day and month are read in
     * that order for the three non-ISO forms, which is how the eval set's documents write them; an impossible date is null.
     */
    fun date(text: String): LocalDate? {
        val iso = DATE_PATTERNS[0].matchEntire(text)
        if (iso != null) return build(iso.groupValues[1], iso.groupValues[2], iso.groupValues[3])
        for (pattern in DATE_PATTERNS.drop(1)) {
            val match = pattern.matchEntire(text) ?: continue
            return build(match.groupValues[3], match.groupValues[2], match.groupValues[1])
        }
        return null
    }

    private fun build(year: String, month: String, day: String): LocalDate? = runCatching {
        LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    }.getOrNull()

    private val MONEY = Regex(
        """(?iu)\s*(€|EUR|\$|USD|£|GBP)?\s*(-?[\d][\d.,\s]*)\s*(€|EUR|\$|USD|£|GBP)?\s*""",
    )

    /** An amount with an optional currency before or after it, written in the canonical form `12.50 EUR`. */
    private fun money(text: String): String? {
        val match = MONEY.matchEntire(text) ?: return null
        val symbol = match.groupValues[1].ifEmpty { match.groupValues[3] }
        val number = ungroupSpaces(match.groupValues[2].trim())
        val amount = amount(number) ?: return null
        val currency = symbol.takeIf { it.isNotEmpty() }?.let(::currencyCode)
        return if (currency == null) amount else "$amount $currency"
    }

    /**
     * The amount with two decimals. The last separator is the decimal point when one or two digits follow it; any other separator is
     * a thousands separator, so `1.234,50` and `1,234.50` are the same amount.
     */
    private fun amount(number: String): String? {
        val negative = number.startsWith("-")
        val digits = number.removePrefix("-")
        val lastSeparator = digits.indexOfLast { it == '.' || it == ',' }
        val (whole, fraction) = if (lastSeparator >= 0 && digits.length - lastSeparator - 1 in 1..2) {
            digits.substring(0, lastSeparator) to digits.substring(lastSeparator + 1)
        } else {
            digits to ""
        }
        // The whole part is digits in groups of three at most, separated by one separator each: `12..50` is not an amount.
        if (!WHOLE_AMOUNT.matches(whole) || !fraction.all { it.isDigit() }) return null
        val wholeDigits = whole.filter { it.isDigit() }
        val cents = fraction.padEnd(2, '0')
        return (if (negative) "-" else "") + wholeDigits.trimStart('0').ifEmpty { "0" } + "." + cents
    }

    private val WHOLE_AMOUNT = Regex("""\d+([.,]\d{3})*""")

    private fun currencyCode(symbol: String): String = when (symbol) {
        "€", "EUR" -> "EUR"
        "$", "USD" -> "USD"
        "£", "GBP" -> "GBP"
        else -> symbol.uppercase(Locale.ROOT)
    }
}

/** A value read from a label on a page: the text after the label, and where it sits (its line). */
data class LabelledValue(
    val raw: String,
    val pageId: String,
    val pageIndex: Int,
    val box: PageBox,
    val literal: String,
)

/**
 * Finds a custom field's value on the page by its label (FR-AI-007 autofill). A line such as `Policy no. 4411-22` gives the value
 * `4411-22` for the field named "Policy no". The value is the text after the label on the same line, up to [MAX_VALUE] characters.
 *
 * A value runs to the end of its line: recognised text keeps words, not the gaps between columns, so a second column on the same line
 * is part of the value. A field whose value is followed by other words on the line is therefore read with those words, and the
 * validator for its kind refuses what does not parse (a number with words after it is not a number).
 */
object LabelledValues {
    private const val MAX_VALUE = 60

    fun find(label: String, pages: List<ExtractionPage>): LabelledValue? {
        val name = label.trim()
        if (name.isEmpty()) return null
        val pattern = Regex("""(?iu)(?<!\p{L})${Regex.escape(name)}(?!\p{L})\s*[:#.\-]?\s*(\S.*)$""")
        for (page in pages.sortedBy { it.pageIndex }) {
            for (line in page.text.lines) {
                val text = line.text
                val match = pattern.find(text) ?: continue
                val value = match.groupValues[1].trim().take(MAX_VALUE)
                // A label followed by punctuation alone (`Policy no.`) has no value.
                if (value.none { it.isLetterOrDigit() }) continue
                // The box is the words the value covers, so the label and any other column on the line stay outside it. The
                // offsets are those of `line.text`, which joins the words with one space each.
                val valueStart = match.groups[1]?.range?.first ?: continue
                var offset = 0
                val starts = line.words.map { word -> offset.also { offset += word.text.length + 1 } }
                val boxes = line.words.indices
                    .filter { index ->
                        val word = line.words[index]
                        word.hasUsableBox && starts[index] + word.text.length > valueStart
                    }
                    .map { line.words[it].bounds }
                if (boxes.isEmpty()) continue
                val box = PageBox(
                    left = boxes.minOf { it[0] },
                    top = boxes.minOf { it[1] },
                    right = boxes.maxOf { it[2] },
                    bottom = boxes.maxOf { it[3] },
                )
                return LabelledValue(raw = value, pageId = page.pageId, pageIndex = page.pageIndex, box = box, literal = value)
            }
        }
        return null
    }
}
