// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.model.findAllIn
import java.time.LocalDate
import java.util.Locale

/** What a thing in the text is (FR-OCR-018). */
enum class EntityKind { PHONE, EMAIL, URL, ADDRESS, DATE, AMOUNT }

/**
 * A phone number, e-mail address, web address, postal address, date or amount found in a page's recognised text (FR-OCR-018).
 *
 * [text] is the thing as written; [value] is what an action uses: the digits of a number with its `+`, a lower-case address, a
 * web address with its scheme, an ISO date, the amount as written. The text is read here and nothing is stored: it is found again
 * from the page each time it is shown.
 */
data class FoundEntity(
    val kind: EntityKind,
    val text: String,
    val value: String,
    val pageIndex: Int,
)

/**
 * Finds the things a person can act on in a page's text (FR-OCR-018).
 *
 * The rules are plain patterns, checked by tests. Where two patterns find the same characters, the one taken first wins, in the
 * order e-mail, web address, date, amount, phone number, street address: an address inside an e-mail is that e-mail, a date with
 * dots is a date and not a phone number, a sum with a currency is an amount. A phone number needs seven to fifteen digits, so a reference number is not one. Dates come from [DateParser], so
 * they follow the same rules as the naming stage.
 */
object EntityFinder {
    /** Every entity in [text] (a page's recognised text), in reading order, none overlapping another. */
    fun find(text: String, pageIndex: Int, locale: Locale, today: LocalDate): List<FoundEntity> {
        val hits = ArrayList<Hit>()
        fun take(hit: Hit) {
            if (hits.none { hit.start < it.end && it.start < hit.end }) hits += hit
        }
        EMAIL.findAllIn(text).forEach { match ->
            take(Hit(EntityKind.EMAIL, match.range.first, match.range.last + 1, match.value, match.value.lowercase(Locale.ROOT)))
        }
        URL.findAllIn(text).forEach { match ->
            val raw = match.value.trimEnd('.', ')', ']', ':')
            take(Hit(EntityKind.URL, match.range.first, match.range.first + raw.length, raw, webAddress(raw)))
        }
        DateParser.find(text, locale, today).forEach { found ->
            take(Hit(EntityKind.DATE, found.start, found.end, found.literal, found.date.toString()))
        }
        AMOUNT.findAllIn(text).forEach { match ->
            val shown = match.value.trim()
            take(Hit(EntityKind.AMOUNT, match.range.first, match.range.first + shown.length, shown, shown))
        }
        // A total written under its label with no currency sign, as a receipt prints it. It is taken after the sums that carry one,
        // so `EUR 14,56` stays one amount, and only a number the label introduces is read.
        LABELLED_AMOUNT.findAllIn(text).forEach { match ->
            val number = match.groups[1] ?: return@forEach
            take(Hit(EntityKind.AMOUNT, number.range.first, number.range.last + 1, number.value, number.value))
        }
        PHONE.findAllIn(text).forEach { match ->
            val shown = match.value.trim()
            val digits = shown.count { it.isDigit() }
            if (digits in MIN_PHONE_DIGITS..MAX_PHONE_DIGITS && !isPrices(shown) && looksLikePhone(text, match.range.first, shown)) {
                take(Hit(EntityKind.PHONE, match.range.first, match.range.first + shown.length, shown, phoneNumber(shown)))
            }
        }
        STREET.findAllIn(text).forEach { match ->
            val shown = match.value.trimEnd()
            take(Hit(EntityKind.ADDRESS, match.range.first, match.range.first + shown.length, shown, shown))
        }
        return hits.sortedBy { it.start }.map { FoundEntity(it.kind, it.text, it.value, pageIndex) }
    }

    private class Hit(val kind: EntityKind, val start: Int, val end: Int, val text: String, val value: String)

    /** The digits of a number, with its leading `+` kept: the form a dialer takes. */
    fun phoneNumber(shown: String): String {
        val digits = shown.filter { it.isDigit() }
        return if (shown.trimStart().startsWith("+")) "+$digits" else digits
    }

    /**
     * The end of a number that spans [start] until [end] of [text], cut before a house number that a street address begins with: a
     * number written `+44 20 7946 0958 12 Baker Street` ends before `12`. Only a house number of one to three digits is cut, so a
     * four-digit group of a number before a street name (`020 7946 0958 Baker Street`) is kept.
     */
    internal fun cutBeforeStreet(text: String, start: Int, end: Int): Int {
        val house = STREET.findAllIn(text).firstOrNull { match ->
            match.range.first in (start + 1) until end && match.value.takeWhile { it.isDigit() }.length <= HOUSE_NUMBER_DIGITS
        } ?: return end
        var cut = house.range.first
        while (cut > start && text[cut - 1].isWhitespace()) cut--
        return cut
    }

    private const val HOUSE_NUMBER_DIGITS = 3

    /** A web address with a scheme: a link without one is opened as `https`. */
    fun webAddress(raw: String): String = when {
        raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> raw
        else -> "https://$raw"
    }

    /**
     * True when a digit run has the shape of a number to call: an international one with its `+`, a national one with its trunk `0`,
     * or one that a phone label names just before it. `Policy 1234-567890` or `INV-2024-00123456` has none of these, so it is a
     * reference, not a number.
     */
    private fun looksLikePhone(text: String, start: Int, shown: String): Boolean =
        shown.startsWith("+") || shown.startsWith("0") ||
            PHONE_LABEL.containsMatchIn(text.substring((start - LABEL_WINDOW).coerceAtLeast(0), start))

    /**
     * True when digit groups are a row of prices (`24.90 49.80`), not a number to call: a group with two decimals stands
     * among groups set apart by spaces. A number written with dots only (`01.23.45.67.89`) is not caught by this.
     */
    private fun isPrices(shown: String): Boolean {
        val groups = shown.split(WHITESPACE)
        return groups.size > 1 && groups.any { PRICE.matches(it) }
    }

    private val WHITESPACE = Regex("""\s+""")
    private val PRICE = Regex("""\d+[.,]\d{2}""")

    private const val MIN_PHONE_DIGITS = 7
    private const val MAX_PHONE_DIGITS = 15

    /** How far back from a digit run a phone label is looked for: long enough for `Telefon:` or `Mobile no.`, no further. */
    private const val LABEL_WINDOW = 16

    /** A word that names a phone number, at the end of the text just before it. */
    private val PHONE_LABEL = Regex(
        """(?iu)(?:tel|telefon|telephone|telefonnummer|t[ée]l[ée]phone|t[ée]l|phone|ph|mobile|mobil|mob|cell|call|fax|handy|rufnummer)""" +
            """\.?\s*[:#.]?\s*$""",
    )

    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,}""")

    private val URL = Regex(
        """(?iu)\b(?:https?://|www\.)[^\s<>"',;]+|""" +
            """\b[a-z0-9][a-z0-9\-]*(?:\.[a-z0-9\-]+)*\.(?:com|org|net|io|co|in|uk|de|fr|info|biz|app|dev|ai|us|ca|au|eu|me|edu|gov)""" +
            """(?:/[^\s<>"',;]*)?\b""",
    )

    /**
     * A sum with a currency, before or after it: `€ 1.250,00`, `$12.50`, `1 250,00 EUR`, `CHF 99`. The currency and the number are on
     * one line: a code at the end of one line and a number at the start of the next are two things, not one amount.
     */
    private val AMOUNT = Regex(
        """(?iu)(?<![\p{L}\d])(?:(?:€|£|[$]|¥|₹|CHF|EUR|USD|GBP|INR|AUD|CAD|JPY)[ \t\u00A0]?\d{1,3}(?:[.,' ]\d{3})*(?:[.,]\d{1,2})?|""" +
            """\d{1,3}(?:[.,' ]\d{3})*(?:[.,]\d{1,2})?[ \t\u00A0]?(?:€|£|EUR|USD|GBP|INR|CHF|AUD|CAD|kr|zł|Kč)(?!\p{L}))(?!\d)""",
    )

    /**
     * A total under its label, with no currency sign: `TOTAL 14.56`, `SUMME 14,56`, `Amount due: 1.250,00`. The number must have two
     * decimals, so a count (`Total 3 items`) is not an amount, and it must not run on into a date (`Total due 17.10.2026`). Only the
     * number is kept, so the label is left out of the amount's text.
     */
    private val LABELLED_AMOUNT = Regex(
        """(?iu)(?<!\p{L})(?:grand\s+total|sub\s?total|total\s+(?:due|amount|payable)|amount\s+due|balance\s+due|total|""" +
            """summe|gesamtbetrag|gesamt|betrag|montant\s+(?:total|dû|du)|total\s+à\s+payer|montant|totale|importe\s+total|importe|""" +
            """total\s+a\s+pagar|suma|somme|to\s+pay)(?!\p{L})[^\n\d]{0,12}(\d+(?:[.,' \u00A0]\d{3})*[.,]\d{2})(?!\d|[.,]\d)""",
    )

    /**
     * A number someone could call: an optional `+` and country code, then digit groups with spaces, dots, dashes or brackets. A
     * group may have up to eight digits, the length of a subscriber number written in one piece (`+49 30 1234567`). The groups are
     * on one line, so numbers in a column are not read as one phone number.
     */
    private val PHONE = Regex(
        """(?<![\p{L}\d@+])(?:\+\d{7,15}|\+?\d{1,4}[ \t\u00A0.\-]?\(?\d{1,4}\)?(?:[ \t\u00A0.\-]\d{2,8}){1,4})(?![\p{L}\d@])""",
    )

    /**
     * A street address: a house number and a street word, or a German street and its number. Internal, because the share-safe
     * check finds postal addresses with the same pattern (A3-015), so the two never disagree on what an address is.
     */
    internal val STREET = Regex(
        // A house number, then a capitalised street name, then the street word. The name is required, so `Send 2 via post` is not an
        // address; the street word is matched without regard to case.
        """\b\d{1,5}[a-zA-Z]?,?\s+(?:\p{Lu}[\p{L}'.\-]*\s+){1,3}?""" +
            """(?iu:street|st|road|rd|avenue|ave|lane|ln|drive|dr|way|boulevard|blvd|place|square|close|terrace|""" +
            """straße|strasse|str|weg|platz|gasse|allee|rue|calle|via|viale|corso|laan|plein)\b\.?|""" +
            """\b(?iu:[\p{L}\-]*(?:straße|strasse|gasse|weg|platz|allee)\s+\d{1,5}[a-z]?)\b""",
    )
}
