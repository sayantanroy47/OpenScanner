// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import java.time.LocalDate
import java.util.Locale

/**
 * Suggests the expiry date of a document from its text (M2 6.6, FR-LIB-015): a date the person can accept with one tap, never one the app sets.
 *
 * Two sources, in this order:
 *
 * - a date written on a line that names an expiry (`Expiry date`, `valid until`, `gültig bis`, `vence`, `scadenza`, and the other
 *   translations in [KEYWORDS]). When several such dates appear, the latest is suggested: a passport lists its issue date and its expiry,
 *   and the expiry is the later one.
 * - the document's own extracted date (2.3's `ExtractedField` for [MetadataField.DATE]), only when it is still in the future. A date in the
 *   past is an issue date, not a deadline, so it is never suggested.
 *
 * The dates come from [DateParser], which rejects a date that cannot exist, so a suggestion is always a real calendar day.
 */
object ExpirySuggester {
    /**
     * Words that mark a line as an expiry, lower-case. A line matches when it contains one of them, so a date on that line is read as an
     * expiry date. The list covers the languages the date reader covers.
     */
    val KEYWORDS: List<String> = listOf(
        "expiry",
        "expiration",
        "expires",
        "expire",
        "valid until",
        "valid till",
        "valid through",
        "good until",
        "gültig bis",
        "ablauf",
        "date d'expiration",
        "expire le",
        "expire fin",
        "valable jusqu",
        "vence",
        "caduca",
        "válido hasta",
        "vigencia",
        "scadenza",
        "valido fino",
        "validade",
        "válido até",
        "vencimento",
        "geldig tot",
        "vervaldatum",
    )

    /** A suggested expiry: the day, the text it was read from, and whether it was read from a line that names an expiry. */
    data class Suggestion(val date: LocalDate, val literal: String, val fromKeyword: Boolean)

    /**
     * The suggestion for a document whose [lines] are its recognised text, with [extractedDate] its own date and [today] the day the
     * deadline is judged against. Null when neither source has a date that would be a deadline.
     */
    fun suggest(lines: List<String>, extractedDate: LocalDate?, locale: Locale, today: LocalDate): Suggestion? {
        // A date on an expiry line that has already passed is an old expiry (`Valid until 2019`), not a deadline, so it is
        // dropped here just as the extracted date is below.
        val keywordDates = lines
            .filter { line -> isExpiryLine(line) }
            .flatMap { line -> DateParser.find(line, locale, today) }
            .filter { it.date.isAfter(today) }
        val latest = keywordDates.maxByOrNull { it.date }
        if (latest != null) return Suggestion(latest.date, latest.literal, fromKeyword = true)
        if (extractedDate != null && extractedDate.isAfter(today)) {
            return Suggestion(extractedDate, extractedDate.toString(), fromKeyword = false)
        }
        return null
    }

    /** Whether a line names an expiry, in any of the languages in [KEYWORDS]. */
    fun isExpiryLine(line: String): Boolean {
        val lower = line.lowercase(Locale.ROOT)
        return KEYWORDS.any { keyword -> lower.contains(keyword) }
    }
}
