// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

/**
 * IBAN check digits, as ISO 13616 defines them: move the first four characters to the end, turn each letter into two digits
 * (A is 10, Z is 35), and the number is valid when it is 1 modulo 97.
 *
 * A payment code carries an IBAN; a bank account whose check digits do not add up is a misread, so the code is refused rather
 * than filed as a payee account.
 */
object Iban {
    private const val MIN_LENGTH: Int = 15
    private const val MAX_LENGTH: Int = 34

    /**
     * The length each country's IBAN has, from the SWIFT IBAN registry. A missing or extra character changes the length, and the mod-97
     * check passes by chance about one time in 97, so the length is checked too. A country not listed here is checked for the general
     * range only, since the registry grows.
     */
    private val LENGTH_BY_COUNTRY: Map<String, Int> = mapOf(
        "AD" to 24, "AE" to 23, "AL" to 28, "AT" to 20, "AZ" to 28, "BA" to 20, "BE" to 16, "BG" to 22, "BH" to 22,
        "BR" to 29, "BY" to 28, "CH" to 21, "CR" to 22, "CY" to 28, "CZ" to 24, "DE" to 22, "DK" to 18, "DO" to 28,
        "EE" to 20, "EG" to 29, "ES" to 24, "FI" to 18, "FO" to 18, "FR" to 27, "GB" to 22, "GE" to 22, "GI" to 23,
        "GL" to 18, "GR" to 27, "GT" to 28, "HR" to 21, "HU" to 28, "IE" to 22, "IL" to 23, "IQ" to 23, "IS" to 26,
        "IT" to 27, "JO" to 30, "KW" to 30, "KZ" to 20, "LB" to 28, "LC" to 32, "LI" to 21, "LT" to 20, "LU" to 20,
        "LV" to 21, "LY" to 25, "MC" to 27, "MD" to 24, "ME" to 22, "MK" to 19, "MR" to 27, "MT" to 31, "MU" to 30,
        "NL" to 18, "NO" to 15, "PK" to 24, "PL" to 28, "PS" to 29, "PT" to 25, "QA" to 29, "RO" to 24, "RS" to 22,
        "SA" to 24, "SC" to 31, "SE" to 24, "SI" to 19, "SK" to 24, "SM" to 27, "ST" to 25, "SV" to 28, "TL" to 23,
        "TN" to 24, "TR" to 26, "UA" to 29, "VA" to 22, "VG" to 24, "XK" to 20,
    )

    /** True when [raw] (spaces allowed, any case) is a structurally valid IBAN with correct check digits. */
    fun isValid(raw: String): Boolean {
        val iban = raw.filterNot { it.isWhitespace() }.uppercase()
        if (iban.length !in MIN_LENGTH..MAX_LENGTH) return false
        if (!iban.take(2).all { it in 'A'..'Z' } || !iban.substring(2, 4).all { it.isDigit() }) return false
        LENGTH_BY_COUNTRY[iban.take(2)]?.let { length -> if (iban.length != length) return false }
        if (!iban.all { it.isLetterOrDigit() && it.code < 128 }) return false
        var remainder = 0
        for (ch in iban.drop(4) + iban.take(4)) {
            remainder = if (ch.isDigit()) {
                (remainder * 10 + ch.digitToInt()) % MODULUS
            } else {
                val value = ch - 'A' + 10
                (remainder * 100 + value) % MODULUS
            }
        }
        return remainder == 1
    }

    /** The IBAN with its spaces removed and letters in capitals: the form it is stored and compared in. */
    fun normalize(raw: String): String = raw.filterNot { it.isWhitespace() }.uppercase()

    private const val MODULUS: Int = 97
}
