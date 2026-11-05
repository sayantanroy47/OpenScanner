// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.domain.correspondent.Iban
import java.util.Locale

/**
 * What a scan's recognised text says about the person it is about (M4 4.1, FR-FRM-005): the values a form may ask for. Each value is a
 * suggestion the person taps into a field; nothing here is written anywhere. A value the text does not hold is null.
 */
data class ScanTextFields(
    val fullName: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val dateOfBirth: String? = null,
    val address: String? = null,
    val postcode: String? = null,
    val iban: String? = null,
)

/**
 * Reads the values a form asks for out of a scan's text, by rules (FR-FRM-005). It is not a model: each value has a shape or a label the
 * rules look for, and text that matches neither gives nothing.
 *
 * - A name follows a `Name:` label: `Full name:`, `Name:` and `Your name:` give the full name, `First name:` and `Given name:` the first
 *   name, `Last name:`, `Surname:` and `Family name:` the last. A label naming something that is not a person (`Company name:`,
 *   `Bank name:`) gives nothing, and so does a value with digits or an e-mail address in it.
 * - An e-mail address and a phone number use the patterns the business card reader uses ([ContactExtractor]).
 * - A date of birth follows a `Date of birth:`, `DOB:` or `Born:` label and must be a date a form writes: a day, a month and a year.
 * - A postcode follows a `Postcode:`, `ZIP:` or `PIN code:` label, or is a UK postcode written in capitals anywhere in the text.
 * - An IBAN is one whose mod-97 check passes ([Iban]).
 * - An address follows an `Address:` label, with the one or two lines under it that read as part of the address.
 */
object ScanTextExtractor {
    fun extract(text: String): ScanTextFields {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val names = names(lines)
        return ScanTextFields(
            fullName = names.full,
            firstName = names.first,
            lastName = names.last,
            email = ContactExtractor.emailsOf(text).firstOrNull(),
            phone = ContactExtractor.phonesOf(text).firstOrNull()?.number,
            dateOfBirth = dateOfBirth(lines),
            address = address(lines),
            postcode = postcode(lines, text),
            iban = Iban.find(text).firstOrNull()?.value,
        )
    }

    // ---- names -----------------------------------------------------------------------------------------------------

    private class Names(val full: String?, val first: String?, val last: String?)

    private fun names(lines: List<String>): Names {
        var full: String? = null
        var first: String? = null
        var last: String? = null
        for (line in lines) {
            val match = NAME_LABEL.matchEntire(line) ?: continue
            val prefix = match.groupValues[1].lowercase(Locale.ROOT)
            val label = match.groupValues[2].lowercase(Locale.ROOT).replace(WHITESPACE, " ")
            val value = cleanName(match.groupValues[3]) ?: continue
            when {
                label.startsWith("first") || label.startsWith("given") -> first = first ?: value
                label.startsWith("last") || label.startsWith("sur") || label.startsWith("family") -> last = last ?: value
                // A plain "Name:" is the full name, unless the word before it says it is some other kind of name.
                prefix.isEmpty() || prefix in GENERIC_NAME_PREFIXES -> full = full ?: value
                prefix in FIRST_NAME_PREFIXES -> first = first ?: value
                prefix in LAST_NAME_PREFIXES -> last = last ?: value
                else -> Unit
            }
        }
        if (full != null && first == null && last == null) {
            // A full name of two or three words gives its first and last word, unless the first word is a title or an initial.
            val words = full.split(' ')
            val head = words.first()
            if (words.size in 2..3 && head.lowercase(Locale.ROOT).trimEnd('.') !in NAME_TITLES && !head.endsWith('.')) {
                first = head
                last = words.last()
            }
        }
        return Names(full = full, first = first, last = last)
    }

    /** The name as written, cut at a comma, a semicolon or a bracket, or null when it is not a name: letters and spaces, one to five words. */
    private fun cleanName(raw: String): String? {
        val value = raw.substringBefore(',').substringBefore(';').substringBefore('(').trim()
        if (!NAME_VALUE.matches(value)) return null
        return value.replace(WHITESPACE, " ")
    }

    // ---- date of birth ---------------------------------------------------------------------------------------------

    private fun dateOfBirth(lines: List<String>): String? {
        for (line in lines) {
            val label = DOB_LABEL.matchEntire(line) ?: continue
            val date = DATE_VALUE.find(label.groupValues[1]) ?: continue
            if (isPlausibleDate(date.value)) return date.value
        }
        return null
    }

    /** A numeric date needs a day up to 31 and a month up to 12 in one of its two orders; a written one needs a month name. */
    private fun isPlausibleDate(text: String): Boolean {
        val numeric = NUMERIC_DATE.matchEntire(text)
        if (numeric != null) {
            val parts = numeric.groupValues.drop(1).map { it.toInt() }
            // A year first (2026-10-18) puts the month and the day second and third.
            val iso = numeric.groupValues[1].length == 4
            val first = if (iso) parts[1] else parts[0]
            val second = if (iso) parts[2] else parts[1]
            return (first in 1..31 && second in 1..12) || (first in 1..12 && second in 1..31)
        }
        val month = MONTH_NAME.find(text)?.value?.lowercase(Locale.ROOT)?.take(3)
        return month != null && month in MONTHS
    }

    // ---- postcode --------------------------------------------------------------------------------------------------

    private fun postcode(lines: List<String>, text: String): String? {
        for (line in lines) {
            val label = POSTCODE_LABEL.matchEntire(line) ?: continue
            val value = label.groupValues[1].trim()
            UK_START.find(value)?.let { return ukPostcode(it.groupValues[1], it.groupValues[2]) }
            val leading = value.split(' ').take(2).joinToString(" ")
            if (leading.any { it.isDigit() }) return leading
        }
        return UK_POSTCODE.find(text)?.let { ukPostcode(it.groupValues[1], it.groupValues[2]) }
    }

    private fun ukPostcode(outward: String, inward: String): String =
        "${outward.uppercase(Locale.ROOT)} ${inward.uppercase(Locale.ROOT)}"

    // ---- address ---------------------------------------------------------------------------------------------------

    private fun address(lines: List<String>): String? {
        for ((index, line) in lines.withIndex()) {
            val label = ADDRESS_LABEL.matchEntire(line) ?: continue
            if (label.groupValues[1].lowercase(Locale.ROOT) in NOT_AN_ADDRESS) continue
            val parts = ArrayList<String>()
            var next = index + 1
            label.groupValues[2].trim().takeIf { it.isNotEmpty() }?.let { parts += it }
            if (parts.isEmpty() && next < lines.size) {
                parts += lines[next]
                next++
            }
            var taken = 0
            while (next < lines.size && taken < MAX_CONTINUATION && looksLikeAddressLine(lines[next])) {
                parts += lines[next]
                next++
                taken++
            }
            val joined = parts.joinToString(", ") { it.trimEnd(',') }
            if (joined.length >= MIN_ADDRESS_LENGTH && joined.any { it.isLetter() }) return joined
        }
        return null
    }

    /** A line can continue an address when it has a few digits (a number, a postcode), and is not a label, an e-mail address or a phone. */
    private fun looksLikeAddressLine(line: String): Boolean {
        val digits = line.count { it.isDigit() }
        return digits in 1..MAX_ADDRESS_DIGITS && line.length <= MAX_ADDRESS_LINE && !line.contains(':') && !line.contains('@')
    }

    // ---- patterns --------------------------------------------------------------------------------------------------

    private const val MAX_CONTINUATION = 2
    private const val MIN_ADDRESS_LENGTH = 5
    private const val MAX_ADDRESS_DIGITS = 6
    private const val MAX_ADDRESS_LINE = 60

    private val WHITESPACE = Regex("""\s+""")

    /** A `Name:` label, with the word before it when there is one (`Last name:` gives `Last`). Group 1 is that word, 2 the label, 3 the value. */
    private val NAME_LABEL = Regex(
        """(?iu)^(?:.*?\b(\w+)\s+)?(surname|family\s+name|first\s+name|given\s+name|last\s+name|full\s+name|name)\s*[:\-]\s*(.+)$""",
    )
    private val NAME_VALUE = Regex("""\p{L}[\p{L}.'\-]*(?: [\p{L}.'\-]+){0,4}""")
    private val GENERIC_NAME_PREFIXES = setOf(
        "your", "applicant", "applicants", "customer", "full", "legal", "person", "personal", "contact", "client", "holder",
        "cardholder", "primary",
    )
    private val FIRST_NAME_PREFIXES = setOf("first", "given")
    private val LAST_NAME_PREFIXES = setOf("last", "sur", "family")
    private val NAME_TITLES = setOf("mr", "mrs", "ms", "miss", "dr", "prof", "sir", "mx")

    private val DOB_LABEL = Regex(
        """(?iu)^.*?\b(?:date\s+of\s+birth|birth\s*date|date\s+born|born\s+on|d\.?\s?o\.?\s?b\.?|born)\b\s*[:\-]?\s*(.*)$""",
    )
    private val DATE_VALUE = Regex(
        """(?iu)\b(\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4}|\d{1,2}\s+[a-z]{3,9}\.?,?\s+\d{4}|[a-z]{3,9}\.?\s+\d{1,2},?\s+\d{4})\b""",
    )
    private val NUMERIC_DATE = Regex("""(\d{1,4})[-/.](\d{1,2})[-/.](\d{1,4})""")
    private val MONTH_NAME = Regex("""(?iu)[a-z]{3,9}""")
    private val MONTHS = setOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private val POSTCODE_LABEL = Regex(
        """(?iu)^.*?\b(?:post\s*code|postal\s+code|zip(?:\s+code)?|pin\s*code)\b\s*[:\-]?\s*(.+)$""",
    )
    private val UK_START = Regex("""^([A-Za-z]{1,2}\d[A-Za-z\d]?)\s?(\d[A-Za-z]{2})\b""")
    private val UK_POSTCODE = Regex("""\b([A-Z]{1,2}\d[A-Z\d]?)\s?(\d[A-Z]{2})\b""")

    private val ADDRESS_LABEL = Regex("""(?iu)^(?:.*?\b(\w+)\s+)?address\s*[:\-]\s*(.*)$""")
    private val NOT_AN_ADDRESS = setOf(
        "email", "e-mail", "mail", "ip", "mac", "web", "url", "memo", "bank", "account", "wallet", "server", "website",
    )
}
