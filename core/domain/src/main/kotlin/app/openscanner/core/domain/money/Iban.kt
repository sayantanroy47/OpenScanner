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

    /** True when [raw] (spaces allowed, any case) is a structurally valid IBAN with correct check digits. */
    fun isValid(raw: String): Boolean {
        val iban = raw.filterNot { it.isWhitespace() }.uppercase()
        if (iban.length !in MIN_LENGTH..MAX_LENGTH) return false
        if (!iban.take(2).all { it in 'A'..'Z' } || !iban.substring(2, 4).all { it.isDigit() }) return false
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
