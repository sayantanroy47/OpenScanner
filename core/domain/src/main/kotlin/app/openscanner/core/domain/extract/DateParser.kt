// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.model.findAllIn
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

/**
 * Finds the dates written in a page's text (FR-AI-004, M1 2.3-02).
 *
 * Three kinds of writing are read:
 *
 * - numeric, with the same separator twice: `17/10/2026`, `17.10.2026`, `10-17-26`, `2026-10-17`;
 * - written, in the languages the app's eval set covers: `17 Oct 2026`, `October 17, 2026`, `17. Oktober 2026`,
 *   `17 octobre 2026`, `17 de octubre de 2026`, `17 ottobre 2026`, `17 oktober 2026`, `17 de outubro de 2026`;
 * - with an ordinal: `17th October 2026`.
 *
 * A numeric date whose first two parts are both 12 or less is ambiguous: `03/04/2026` is 3 April in most of the world and 4
 * March in the United States. The reader resolves it by the locale's order (day first in most places, month first in the
 * United States, year first in Japan, Korea and China), and marks it [Found.ambiguous] so its confidence can be lower. A part
 * over 12 settles the order by itself, whatever the locale says.
 *
 * A date that cannot exist is rejected rather than corrected: 31 February, month 13, a year outside [MIN_YEAR] .. the year
 * after [today] plus ten. Dates far in the future are how a due date or a wrong OCR digit gets in, so they are not kept.
 */
object DateParser {
    /** A date found in [literal] at [start] until [end] (exclusive). */
    data class Found(
        val date: LocalDate,
        val start: Int,
        val end: Int,
        /** The text the date was read from, exactly as written. */
        val literal: String,
        /** True when the parts could have been read in either order and the locale's order was used. */
        val ambiguous: Boolean,
    )

    /** How the parts of a numeric date are ordered in a locale. */
    enum class Order { DAY_FIRST, MONTH_FIRST, YEAR_FIRST }

    /** The earliest year a date may have: a birth date on an ID is a real date, and anything older is OCR noise. */
    const val MIN_YEAR: Int = 1900

    /** How many years after [today] a date may fall. */
    const val MAX_YEARS_AHEAD: Int = 10

    /** The order a locale writes numeric dates in. */
    fun orderFor(locale: Locale): Order = when {
        locale.country == "US" || locale.country == "PH" -> Order.MONTH_FIRST
        locale.language in YEAR_FIRST_LANGUAGES -> Order.YEAR_FIRST
        else -> Order.DAY_FIRST
    }

    /** The month a name in the languages this reader covers stands for (`Oktober`, `févr`, `Sept`), or 0 when it is not a month. */
    fun monthNumber(name: String): Int = MONTHS[name.lowercase(Locale.ROOT)] ?: 0

    /** Every date in [text], in the order they appear, none overlapping another. */
    fun find(text: String, locale: Locale, today: LocalDate): List<Found> {
        val order = orderFor(locale)
        val found = ArrayList<Found>()
        NUMERIC.findAllIn(text).forEach { match ->
            numeric(match, order, today)?.let { found += it }
        }
        DAY_FIRST_WRITTEN.findAllIn(text).forEach { match ->
            written(match, dayGroup = 1, monthGroup = 2, yearGroup = 3, today = today)?.let { found += it }
        }
        MONTH_FIRST_WRITTEN.findAllIn(text).forEach { match ->
            written(match, dayGroup = 2, monthGroup = 1, yearGroup = 3, today = today)?.let { found += it }
        }
        return found.sortedBy { it.start }.fold(ArrayList<Found>()) { kept, next ->
            if (kept.none { next.start < it.end && it.start < next.end }) kept.add(next)
            kept
        }
    }

    /** The date [literal] is, when the whole of it is one date; null otherwise. Used to check a value against its source. */
    fun parseWhole(literal: String, locale: Locale, today: LocalDate): LocalDate? {
        val trimmed = literal.trim()
        return find(trimmed, locale, today).firstOrNull { it.start == 0 && it.end == trimmed.length }?.date
    }

    private fun numeric(match: MatchResult, order: Order, today: LocalDate): Found? {
        val first = match.groupValues[1]
        val second = match.groupValues[3].toInt()
        val lastText = match.groupValues[4]
        val last = lastText.toInt()
        val year: Int
        val month: Int
        val day: Int
        val ambiguous: Boolean
        if (first.length == 4) {
            // Year first: 2026-10-17, 2026.10.17. The order is fixed, so nothing is ambiguous.
            year = first.toInt()
            month = second
            day = last
            ambiguous = false
        } else {
            val a = first.toInt()
            val b = second
            year = if (lastText.length == 2) fullYear(last, today) else last
            val dayFirst = when {
                a > MONTHS_IN_YEAR -> true
                b > MONTHS_IN_YEAR -> false
                else -> order != Order.MONTH_FIRST
            }
            ambiguous = a <= MONTHS_IN_YEAR && b <= MONTHS_IN_YEAR && a != b
            day = if (dayFirst) a else b
            month = if (dayFirst) b else a
        }
        val date = build(year, month, day, today) ?: return null
        return Found(date, match.range.first, match.range.last + 1, match.value, ambiguous)
    }

    private fun written(
        match: MatchResult,
        dayGroup: Int,
        monthGroup: Int,
        yearGroup: Int,
        today: LocalDate,
    ): Found? {
        val month = MONTHS[match.groupValues[monthGroup].lowercase(Locale.ROOT)] ?: return null
        val day = match.groupValues[dayGroup].toInt()
        val yearText = match.groupValues[yearGroup]
        val year = if (yearText.length == 2) fullYear(yearText.toInt(), today) else yearText.toInt()
        val date = build(year, month, day, today) ?: return null
        return Found(date, match.range.first, match.range.last + 1, match.value, ambiguous = false)
    }

    /**
     * The full year a two-digit year stands for: the latest century-year that is not after the last year a date may have.
     * With today in 2026 that last year is 2036, so `36` is 2036 and `37` is 1937. A fixed century would reject a birth year
     * such as 1937 (read as 2037), which is a real date on an ID card, while a future date is still refused by [build].
     */
    private fun fullYear(twoDigits: Int, today: LocalDate): Int {
        val latest = today.year + MAX_YEARS_AHEAD
        val century = latest - latest % CENTURY
        val candidate = century + twoDigits
        return if (candidate <= latest) candidate else candidate - CENTURY
    }

    /** A date from its parts, or null when it does not exist or falls outside the years a document can carry. */
    private fun build(year: Int, month: Int, day: Int, today: LocalDate): LocalDate? {
        if (year < MIN_YEAR || year > today.year + MAX_YEARS_AHEAD) return null
        return try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }
    }

    private const val MONTHS_IN_YEAR = 12
    private const val CENTURY = 100

    /** Languages that write the year first in a numeric date. */
    private val YEAR_FIRST_LANGUAGES = setOf("ja", "ko", "zh", "hu", "sv", "lt")

    /** Month names and their short forms, lower case, in the languages the eval set covers. */
    private val MONTHS: Map<String, Int> = mapOf(
        // English, full and short
        "january" to 1, "jan" to 1, "february" to 2, "feb" to 2, "march" to 3, "mar" to 3, "april" to 4, "apr" to 4,
        "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7, "august" to 8, "aug" to 8, "september" to 9,
        "sept" to 9, "sep" to 9, "october" to 10, "oct" to 10, "november" to 11, "nov" to 11, "december" to 12, "dec" to 12,
        // German
        "januar" to 1, "jänner" to 1, "februar" to 2, "märz" to 3, "maerz" to 3, "marz" to 3, "mär" to 3, "mrz" to 3,
        "mai" to 5, "juni" to 6, "juli" to 7, "oktober" to 10, "okt" to 10, "dezember" to 12, "dez" to 12,
        // French
        "janvier" to 1, "janv" to 1, "février" to 2, "fevrier" to 2, "févr" to 2, "fevr" to 2, "mars" to 3, "avril" to 4,
        "avr" to 4, "juin" to 6, "juillet" to 7, "juil" to 7, "août" to 8, "aout" to 8, "septembre" to 9, "octobre" to 10,
        "novembre" to 11, "décembre" to 12, "decembre" to 12, "déc" to 12,
        // Spanish and Portuguese
        "enero" to 1, "ene" to 1, "febrero" to 2, "fev" to 2, "marzo" to 3, "abril" to 4, "abr" to 4, "mayo" to 5,
        "junio" to 6, "julio" to 7, "agosto" to 8, "ago" to 8, "septiembre" to 9, "setiembre" to 9, "octubre" to 10,
        "noviembre" to 11, "diciembre" to 12, "dic" to 12, "janeiro" to 1, "fevereiro" to 2, "março" to 3, "marco" to 3,
        "maio" to 5, "junho" to 6, "julho" to 7, "setembro" to 9, "set" to 9, "outubro" to 10, "out" to 10,
        "novembro" to 11, "dezembro" to 12,
        // Italian
        "gennaio" to 1, "gen" to 1, "febbraio" to 2, "aprile" to 4, "maggio" to 5, "mag" to 5, "giugno" to 6, "giu" to 6,
        "luglio" to 7, "lug" to 7, "settembre" to 9, "ottobre" to 10, "ott" to 10, "dicembre" to 12,
        // Dutch
        "januari" to 1, "februari" to 2, "maart" to 3, "mrt" to 3, "mei" to 5, "augustus" to 8,
    )

    private val MONTH_PATTERN: String = MONTHS.keys.sortedByDescending { it.length }
        .joinToString("|") { Regex.escape(it) }

    private val NUMERIC = Regex("""(?<!\d)(\d{1,4})([./-])(\d{1,2})\2(\d{4}|\d{2})(?!\d)""")
    // (?iu): the Unicode flag makes the case-insensitive match fold accented capitals too, so `17 FÉVRIER 2026` and `MÄRZ` are read.
    // A written date may also have dashes between its parts (`17-Oct-2026`), which bank and tax papers print.
    private val DAY_FIRST_WRITTEN = Regex(
        """(?iu)(?<![\p{L}\d])(\d{1,2})(?:st|nd|rd|th|\.)?[\s\-]+(?:de\s+)?($MONTH_PATTERN)\.?,?[\s\-]+(?:de\s+|of\s+)?(\d{4}|\d{2})(?!\d)""",
    )
    private val MONTH_FIRST_WRITTEN = Regex(
        """(?iu)(?<![\p{L}\d])($MONTH_PATTERN)\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4}|\d{2})(?!\d)""",
    )
}
