// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

/**
 * The check digits of the tax numbers the app recognises (M6 6.1-04, FR-AI-006), each from its published algorithm.
 *
 * A value is kept only when its format and its check digit agree. A number in a format this object cannot check is not kept at all:
 * a tax number the app cannot verify is a guess, and a guess is not shown as a correspondent's identifier. Every function takes the
 * number upper-cased and with its spaces removed.
 */
object TaxIdChecks {
    enum class Kind { GERMAN_VAT, FR_VAT, IT_VAT, ES_VAT, NL_VAT, BE_VAT, GB_VAT, INDIAN_GST, US_EIN }

    // The shapes are compiled once: every candidate identifier is checked against several of them (library-organise #25).
    private val germanVatShape = Regex("""DE\d{9}""")
    private val frenchVatShape = Regex("""FR[0-9A-Z]{2}\d{9}""")
    private val italianVatShape = Regex("""IT\d{11}""")
    private val spanishVatShape = Regex("""ES[A-HJKNPQRSUVW]\d{7}[0-9A-J]""")
    private val dutchVatShape = Regex("""NL\d{9}B\d{2}""")
    private val belgianVatShape = Regex("""BE[01]\d{9}""")
    private val ukVatShape = Regex("""GB\d{9}""")
    private val nineDigits = Regex("""\d{9}""")
    private val elevenDigits = Regex("""\d{11}""")
    private val spanishCifShape = Regex("""[A-HJKNPQRSUVW]\d{7}[0-9A-J]""")
    private val dutchBodyShape = Regex("""\d{9}B\d{2}""")
    private val belgianBodyShape = Regex("""[01]\d{9}""")
    private val gstShape = Regex("""\d{2}[A-Z]{5}\d{4}[A-Z][A-Z0-9]Z[A-Z0-9]""")

    /** The kind of an EU or UK VAT number whose check digit is right, or null. [value] starts with its country code. */
    fun vat(value: String): Kind? = when {
        value.matches(germanVatShape) && germanVat(value.substring(2)) -> Kind.GERMAN_VAT
        value.matches(frenchVatShape) && frenchVat(value.substring(2)) -> Kind.FR_VAT
        value.matches(italianVatShape) && italianVat(value.substring(2)) -> Kind.IT_VAT
        value.matches(spanishVatShape) && spanishCif(value.substring(2)) -> Kind.ES_VAT
        value.matches(dutchVatShape) && dutchVat(value.substring(2)) -> Kind.NL_VAT
        value.matches(belgianVatShape) && belgianVat(value.substring(2)) -> Kind.BE_VAT
        value.matches(ukVatShape) && ukVat(value.substring(2)) -> Kind.GB_VAT
        else -> null
    }

    /**
     * Germany (USt-IdNr): nine digits; the ninth is the ISO 7064 MOD 11,10 check digit of the first eight.
     * Example: DE136695976 is valid; DE123456789 is not.
     */
    fun germanVat(digits: String): Boolean {
        if (!digits.matches(nineDigits)) return false
        var product = 10
        for (i in 0 until 8) {
            var sum = (digits[i] - '0' + product) % 10
            if (sum == 0) sum = 10
            product = (sum * 2) % 11
        }
        var check = 11 - product
        if (check == 10) check = 0
        return check == digits[8] - '0'
    }

    /**
     * France (TVA intracommunautaire): a two-digit key, then the nine-digit SIREN. Key = (12 + 3 × (SIREN mod 97)) mod 97. A key with
     * letters belongs to the newer scheme, which has no public formula here, so it is not checked. Example: FR40303265045 is valid.
     */
    fun frenchVat(value: String): Boolean {
        if (!value.matches(elevenDigits)) return false
        val key = value.substring(0, 2).toInt()
        val siren = value.substring(2).toLong()
        return (12 + 3 * (siren % 97)) % 97 == key.toLong()
    }

    /**
     * Italy (partita IVA): eleven digits. The odd positions are summed, the even ones doubled (with 9 taken off a doubled digit over 9),
     * and the check digit is what brings the total to a multiple of ten. Example: IT00743110157 is valid.
     */
    fun italianVat(digits: String): Boolean {
        if (!digits.matches(elevenDigits)) return false
        var sum = 0
        for (i in 0 until 10) {
            val d = digits[i] - '0'
            sum += if (i % 2 == 0) {
                d
            } else {
                val doubled = d * 2
                if (doubled > 9) doubled - 9 else doubled
            }
        }
        return (10 - sum % 10) % 10 == digits[10] - '0'
    }

    /**
     * Spain (CIF, the company form of the tax number): a letter, seven digits, and a control character. The odd positions are doubled and
     * their digits summed, the even ones summed as they are; the control is the digit, or the letter at that index of "JABCDEFGHI".
     * The organisation type sets which one is printed: K, P, Q, R, S, N and W take the letter; A, B, E and H take the digit; the other
     * types take either. The AEAT does not publish this table, so it follows the published implementations (python-stdnum, recon),
     * which agree on the letter set. Example: ESA58818501 is valid; ESK1234567D is valid; ESK12345674 is not.
     */
    fun spanishCif(value: String): Boolean {
        if (!value.matches(spanishCifShape)) return false
        var sum = 0
        for (i in 0 until 7) {
            val d = value[1 + i] - '0'
            sum += if (i % 2 == 0) {
                val doubled = d * 2
                doubled / 10 + doubled % 10
            } else {
                d
            }
        }
        val control = (10 - sum % 10) % 10
        val digit = control.toString()[0]
        val letter = "JABCDEFGHI"[control]
        return when (value[0]) {
            in "KPQRSNW" -> value[8] == letter
            in "ABEH" -> value[8] == digit
            else -> value[8] == digit || value[8] == letter
        }
    }

    /**
     * Netherlands (BTW): NL, nine digits of RSIN, B, two digits. The RSIN passes the eleven-test: the first eight digits weighted 9 down
     * to 2, the ninth taken off with weight 1, and the total a multiple of eleven. Example: NL004495445B01 is valid.
     */
    fun dutchVat(value: String): Boolean {
        if (!value.matches(dutchBodyShape)) return false
        var sum = 0
        for (i in 0 until 8) sum += (value[i] - '0') * (9 - i)
        sum -= value[8] - '0'
        return sum % 11 == 0
    }

    /**
     * Belgium (BTW): ten digits starting with 0 or 1. The last two are 97 minus the first eight, taken modulo 97. Example: BE0403170701 is
     * valid.
     */
    fun belgianVat(digits: String): Boolean {
        if (!digits.matches(belgianBodyShape)) return false
        val body = digits.substring(0, 8).toLong()
        return 97 - body % 97 == digits.substring(8).toLong()
    }

    /**
     * United Kingdom (VAT): nine digits. The first seven are weighted 8 down to 2, and the two check digits are added as a two-digit
     * number; the total is a multiple of 97. Example: GB999999973 is valid. A number is valid by this test or by the 9755 test below.
     */
    fun ukVat(digits: String): Boolean = ukVatStandard(digits) || ukVat9755(digits)

    private fun ukWeightedTotal(digits: String): Int {
        var sum = 0
        for (i in 0 until 7) sum += (digits[i] - '0') * (8 - i)
        return sum + digits.substring(7).toInt()
    }

    /** The standard mod-97 test of a nine-digit UK number: the weighted total of the first seven digits and the check digits is a multiple of 97. */
    fun ukVatStandard(digits: String): Boolean {
        if (!digits.matches(nineDigits)) return false
        return ukWeightedTotal(digits) % 97 == 0
    }

    /**
     * The 9755 variant of the UK check: the same total, with 55 taken off it before the mod-97 test, for the numbers HMRC issues
     * under this scheme. Example: GB999999931 is valid by it and not by the standard test. The rule as HMRC publishes it, including
     * which numbers the offset applies to, was not checked against the notice here; the test is the arithmetic only.
     */
    fun ukVat9755(digits: String): Boolean {
        if (!digits.matches(nineDigits)) return false
        return Math.floorMod(ukWeightedTotal(digits) - UK_9755_OFFSET, 97) == 0
    }

    private const val UK_9755_OFFSET = 55

    /**
     * India (GSTIN): fifteen characters. The first fourteen are weighted 1 and 2 alternately, each character's value (digits 0-9, letters
     * A-Z as 10-35) is multiplied, and the product is reduced to the sum of its quotient and remainder by 36. The fifteenth is the character
     * that makes the total a multiple of 36. Example: 27AAPFU0939F1ZV is valid; 27AAPFU0939F1ZW is not.
     */
    fun gstin(value: String): Boolean {
        if (!value.matches(gstShape)) return false
        var sum = 0
        for (i in 0 until 14) {
            val product = charValue(value[i]) * (if (i % 2 == 0) 1 else 2)
            sum += product / 36 + product % 36
        }
        val check = (36 - sum % 36) % 36
        return charValue(value[14]) == check
    }

    private fun charValue(c: Char): Int = if (c.isDigit()) c - '0' else c - 'A' + 10

    /**
     * United States (EIN): nine digits. The IRS assigns the first two (the campus prefix), and only some are in use; this checks the prefix
     * against those ranges and nothing else, because an EIN has no check digit.
     */
    fun usEinPrefixValid(digits: String): Boolean {
        if (!digits.matches(nineDigits)) return false
        val prefix = digits.substring(0, 2).toInt()
        return prefix in 1..6 || prefix in 10..16 || prefix in 20..27 || prefix in 30..39 || prefix in 40..48 ||
            prefix in 50..68 || prefix in 71..77 || prefix in 80..88 || prefix in 90..95 || prefix in 98..99
    }
}
