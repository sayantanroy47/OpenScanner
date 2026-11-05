// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

/**
 * The special formats of Acrobat's `AFSpecial_Format` and `AFSpecial_Keystroke` (M4 4.1, FR-FRM-004): a US zip code, a zip code with
 * its four-digit extension, a telephone number and a social security number. The argument is the format's index: 0 zip, 1 zip + 4,
 * 2 phone, 3 SSN. A value is formatted only when it has exactly the digits the format needs (zip + 4 also takes a plain five-digit zip);
 * anything else is shown as typed, so a half-entered number is never reformatted into a wrong one.
 */
object AcrobatSpecial {
    const val ZIP: Int = 0
    const val ZIP_PLUS_FOUR: Int = 1
    const val PHONE: Int = 2
    const val SSN: Int = 3

    /** The mask each format is written in: `#` is a digit. */
    private val MASKS: Map<Int, String> = mapOf(
        ZIP to "#####",
        ZIP_PLUS_FOUR to "#####-####",
        PHONE to "(###) ###-####",
        SSN to "###-##-####",
    )

    /** The digits a complete value of [format] holds. */
    fun digitsOf(format: Int): Int? = MASKS[format]?.count { it == '#' }

    /** The value written in [format], or the text unchanged when it does not hold exactly the digits the format needs. */
    fun format(text: String, format: Int): String {
        val mask = MASKS[format] ?: return text
        val digits = text.filter { it.isDigit() }
        val needed = mask.count { it == '#' }
        val chosen = when {
            digits.length == needed -> mask
            format == ZIP_PLUS_FOUR && digits.length == ZIP_DIGITS -> MASKS.getValue(ZIP)
            else -> return text
        }
        return fill(chosen, digits)
    }

    /**
     * Whether [candidate] is a typing of [format]: only digits and the mask's own punctuation, and no more digits than the format holds.
     * The empty field is allowed.
     */
    fun acceptsKeystroke(candidate: String, format: Int): Boolean {
        // An index with no mask cannot be checked, so it is allowed, as an unknown date index is: refusing every key would leave the
        // field unable to take a value.
        val mask = MASKS[format] ?: return true
        val digitLimit = mask.count { it == '#' }
        var digits = 0
        for (c in candidate) {
            when {
                c.isDigit() -> digits++
                c != '#' && c in mask -> Unit
                else -> return false
            }
        }
        return digits <= digitLimit
    }

    /** Whether [text] is empty or holds a complete value of [format]. */
    fun isComplete(text: String, format: Int): Boolean {
        if (text.isEmpty()) return true
        val needed = digitsOf(format) ?: return true
        val digits = text.count { it.isDigit() }
        return digits == needed || (format == ZIP_PLUS_FOUR && digits == ZIP_DIGITS)
    }

    private const val ZIP_DIGITS: Int = 5

    private fun fill(mask: String, digits: String): String {
        val out = StringBuilder()
        var next = 0
        for (c in mask) {
            if (c == '#') {
                out.append(digits[next])
                next++
            } else {
                out.append(c)
            }
        }
        return out.toString()
    }
}
