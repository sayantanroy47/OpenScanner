// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pii

import java.time.LocalDate

/**
 * The checks that decide whether a string that looks like personal data is one (FR-AI-018).
 *
 * A pattern alone finds too much: any sixteen digits look like a card. Each kind is accepted only when its published
 * check passes, which is what lets the detector promise a precision and not just a recall. Every function here is pure,
 * so it is tested on the JVM with the reference vectors each standard publishes.
 */
object PiiValidators {
    /**
     * Luhn (ISO/IEC 7812, the check digit on payment cards): from the right, every second digit doubles, and the sum of
     * the digits of the doubled values, with the others, is a multiple of ten. Non-digits fail.
     */
    fun luhn(digits: String): Boolean {
        if (digits.length < 2 || !digits.all { isAsciiDigit(it) }) return false
        var sum = 0
        var doubled = false
        for (i in digits.indices.reversed()) {
            var value = digits[i] - '0'
            if (doubled) {
                value *= 2
                if (value > 9) value -= 9
            }
            sum += value
            doubled = !doubled
        }
        return sum % 10 == 0
    }

    /**
     * Whether a card's leading digits and length match a network this detector knows (Visa, Mastercard, American
     * Express, Discover, Diners Club, JCB, Maestro). A Luhn-valid string with no such prefix is an order number.
     */
    fun cardNetworkPlausible(digits: String): Boolean {
        if (!digits.all { isAsciiDigit(it) } || digits.length !in CARD_LENGTHS) return false
        val two = digits.take(2).toIntOrNull() ?: -1
        val three = digits.take(3).toIntOrNull() ?: -1
        val four = digits.take(4).toIntOrNull() ?: -1
        val len = digits.length
        return when {
            digits.startsWith("4") -> len == 13 || len == 16 || len == 19
            two == 34 || two == 37 -> len == 15
            two in 51..55 || four in 2221..2720 -> len == 16
            digits.startsWith("6011") || two == 65 || three in 644..649 -> len in 16..19
            two == 36 || three in 300..305 -> len in 14..16
            four in 3528..3589 -> len in 16..19
            two == 50 || two in 56..69 -> len in 13..19
            else -> false
        }
    }

    /**
     * ISO 13616 IBAN: the length the country's registry gives (when it is in [IBAN_LENGTHS]), and mod 97 of the number
     * rearranged and with its letters as 10 to 35, equal to 1. Spaces are the caller's to remove.
     */
    fun iban(value: String): Boolean {
        val s = value.uppercase()
        if (s.length !in 15..34) return false
        if (!s.all { it in '0'..'9' || it in 'A'..'Z' }) return false
        if (!s[0].isLetter() || !s[1].isLetter() || !s[2].isDigit() || !s[3].isDigit()) return false
        IBAN_LENGTHS[s.substring(0, 2)]?.let { if (s.length != it) return false }
        val rearranged = s.substring(4) + s.substring(0, 4)
        var remainder = 0
        for (ch in rearranged) {
            remainder = if (ch in 'A'..'Z') {
                (remainder * 100 + (ch - 'A' + 10)) % 97
            } else {
                (remainder * 10 + (ch - '0')) % 97
            }
        }
        return remainder == 1
    }

    /**
     * Verhoeff (1969), the check digit of the Aadhaar number. A dihedral-group check that catches every single-digit
     * error and every adjacent transposition, which Luhn does not.
     */
    fun verhoeff(digits: String): Boolean {
        if (digits.isEmpty() || !digits.all { isAsciiDigit(it) }) return false
        var c = 0
        for (i in digits.indices.reversed()) {
            val digit = digits[i] - '0'
            c = VERHOEFF_D[c][VERHOEFF_P[(digits.length - 1 - i) % 8][digit]]
        }
        return c == 0
    }

    /**
     * The Indian PAN (Income Tax Department): five letters, four digits, one letter. The fourth letter names the kind of
     * holder (individual, company, HUF, firm, association, trust, body of individuals, local authority, artificial juridical
     * person, government), and a PAN whose fourth letter is none of those is not one.
     */
    fun indianPan(value: String): Boolean {
        if (value.length != 10) return false
        if (!value.take(5).all { it in 'A'..'Z' } || !value.substring(5, 9).all { isAsciiDigit(it) }) return false
        if (value[9] !in 'A'..'Z') return false
        return value[3] in PAN_HOLDER_TYPES
    }

    /**
     * The US Social Security number's structural rules (SSA, "Social Security Number Randomization" and the published
     * invalid ranges): the area is not 000, 666 or 900 to 999, the group is not 00, the serial is not 0000.
     */
    fun ussSsn(area: String, group: String, serial: String): Boolean {
        if (area.length != 3 || group.length != 2 || serial.length != 4) return false
        if (!(area + group + serial).all { isAsciiDigit(it) }) return false
        val areaNumber = area.toInt()
        if (areaNumber == 0 || areaNumber == 666 || areaNumber >= 900) return false
        return group != "00" && serial != "0000"
    }

    /**
     * An email address's shape: a local part without leading, trailing or doubled dots, and a domain with at least one dot
     * whose last label is letters. This is structure, not deliverability.
     */
    fun email(value: String): Boolean {
        val at = value.indexOf('@')
        if (at <= 0 || at != value.lastIndexOf('@')) return false
        val local = value.substring(0, at)
        val domain = value.substring(at + 1)
        if (local.startsWith('.') || local.endsWith('.') || local.contains("..")) return false
        val labels = domain.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) return false
        return labels.last().length >= 2 && labels.last().all { it in 'a'..'z' || it in 'A'..'Z' }
    }

    /** A real calendar date (leap years included) that a person could have been born on: after 1899 and not in the future. */
    fun plausibleBirthDate(year: Int, month: Int, day: Int, today: LocalDate): Boolean {
        val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return false
        return year >= MIN_BIRTH_YEAR && !date.isAfter(today)
    }

    /** True when every character is an ASCII digit. The detector never reads other digit forms as digits. */
    fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    /** The number of digits a phone number may have (E.164 allows fifteen; eight is the shortest real one). */
    const val MIN_PHONE_DIGITS = 8
    const val MAX_PHONE_DIGITS = 15

    private const val MIN_BIRTH_YEAR = 1900

    private val CARD_LENGTHS = 12..19

    private const val PAN_HOLDER_TYPES = "ABCFGHJLPT"

    /** ISO 13616 registry lengths for the countries most people hold an account in. */
    private val IBAN_LENGTHS = mapOf(
        "AT" to 20, "BE" to 16, "CH" to 21, "DE" to 22, "DK" to 18, "ES" to 24, "FI" to 18, "FR" to 27, "GB" to 22,
        "IE" to 22, "IT" to 27, "LU" to 20, "NL" to 18, "NO" to 15, "PL" to 28, "PT" to 25, "SE" to 24,
    )

    private val VERHOEFF_D = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5),
        intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
        intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7),
        intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8),
        intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
        intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2),
        intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3),
        intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
    )

    private val VERHOEFF_P = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4),
        intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
        intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7),
        intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0),
        intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
        intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5),
        intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8),
    )
}
