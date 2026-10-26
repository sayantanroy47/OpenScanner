// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import kotlinx.serialization.Serializable

/** The three machine-readable-zone layouts of ICAO Doc 9303: [TD1] cards, [TD2] larger cards, [TD3] passports. */
@Serializable
enum class MrzFormat(val lines: Int, val width: Int) {
    TD1(lines = 3, width = 30),
    TD2(lines = 2, width = 36),
    TD3(lines = 2, width = 44),
}

/**
 * One check digit and whether it matched.
 *
 * @param name which field it guards, as a stable key (`documentNumber`, `birthDate`, `expiryDate`, `personalNumber`,
 *   `composite`).
 */
@Serializable
data class MrzCheck(val name: String, val expected: Int?, val found: Int?) {
    /** A digit that could not be read is not a digit that matched. */
    val valid: Boolean get() = expected != null && expected == found
}

/**
 * What a machine-readable zone says (FR-CAP-020).
 *
 * Dates stay as the six characters `YYMMDD` the zone carries: a two-digit year does not say which century, and guessing
 * is a decision for the screen that shows it ([birthDateText], [expiryDateText]).
 */
@Serializable
data class MrzData(
    val format: MrzFormat,
    val documentCode: String,
    val issuingState: String,
    val surname: String,
    val givenNames: String,
    val documentNumber: String,
    val nationality: String,
    val birthDate: String,
    val sex: String,
    val expiryDate: String,
    val optionalData: String,
    val checks: List<MrzCheck>,
    val lines: List<String>,
) {
    /** True when every check digit matched. A zone with one wrong digit is shown, flagged, never silently fixed. */
    val allValid: Boolean get() = checks.all { it.valid }

    /** The checks that did not match, so the screen can mark the field each one guards. */
    val invalid: List<MrzCheck> get() = checks.filterNot { it.valid }

    val birthDateText: String get() = MrzDates.format(birthDate, MrzDates.Kind.BIRTH)
    val expiryDateText: String get() = MrzDates.format(expiryDate, MrzDates.Kind.EXPIRY)

    /** True when the field named [check] failed its check digit. */
    fun isFlagged(check: String): Boolean = checks.any { it.name == check && !it.valid }
}

/** `YYMMDD` to `YYYY-MM-DD`: a birth date is in the past, an expiry date is within fifty years of now. */
object MrzDates {
    enum class Kind { BIRTH, EXPIRY }

    fun format(yymmdd: String, kind: Kind, currentYear: Int = java.time.Year.now().value): String {
        if (yymmdd.length != 6 || yymmdd.any { !it.isDigit() }) return ""
        val yy = yymmdd.substring(0, 2).toInt()
        val month = yymmdd.substring(2, 4)
        val day = yymmdd.substring(4, 6)
        val century = currentYear / 100 * 100
        val year = when (kind) {
            // A birth year in the future is last century's.
            Kind.BIRTH -> if (century + yy > currentYear) century - 100 + yy else century + yy

            // A card is valid for ten to fifteen years; one that expired up to fifty years ago is still this century's.
            Kind.EXPIRY -> if (century + yy > currentYear + EXPIRY_LOOKAHEAD) century - 100 + yy else century + yy
        }
        // Locale.ROOT keeps the digits ASCII: a device set to Arabic would otherwise print Arabic-Indic digits in the date.
        return String.format(java.util.Locale.ROOT, "%04d-%s-%s", year, month, day)
    }

    private const val EXPIRY_LOOKAHEAD = 50
}

/** Reads the lines of a zone: the layout, the fields and the check digits. */
object MrzParser {
    /** The weights ICAO 9303 gives to a check digit, repeating. */
    private val WEIGHTS = intArrayOf(7, 3, 1)

    /** The check digit of [text]: `0-9` are themselves, `A-Z` are 10 to 35, `<` is 0. Null for any other character. */
    fun checkDigit(text: String): Int? {
        var sum = 0
        text.forEachIndexed { i, c ->
            val value = when (c) {
                in '0'..'9' -> c - '0'
                in 'A'..'Z' -> c - 'A' + 10
                '<' -> 0
                else -> return null
            }
            sum += value * WEIGHTS[i % 3]
        }
        return sum % 10
    }

    /** The layout whose line count and width match [lines], or null. */
    fun formatOf(lines: List<String>): MrzFormat? =
        MrzFormat.entries.firstOrNull { f -> lines.size == f.lines && lines.all { it.length == f.width } }

    /** Parses [lines] (already cleaned: upper case, `<` for filler). Null when they are not a zone. */
    fun parse(lines: List<String>): MrzData? = when (formatOf(lines)) {
        MrzFormat.TD3 -> td3(lines)
        MrzFormat.TD2 -> td2(lines)
        MrzFormat.TD1 -> td1(lines)
        null -> null
    }

    private fun td3(lines: List<String>): MrzData {
        val (one, two) = lines
        val names = splitNames(one.substring(5))
        return MrzData(
            format = MrzFormat.TD3,
            documentCode = fill(one.substring(0, 2)),
            issuingState = fill(one.substring(2, 5)),
            surname = names.first,
            givenNames = names.second,
            documentNumber = fill(two.substring(0, 9)),
            nationality = fill(two.substring(10, 13)),
            birthDate = two.substring(13, 19),
            sex = sex(two[20]),
            expiryDate = two.substring(21, 27),
            optionalData = fill(two.substring(28, 42)),
            checks = listOf(
                check("documentNumber", two.substring(0, 9), two[9]),
                check("birthDate", two.substring(13, 19), two[19]),
                check("expiryDate", two.substring(21, 27), two[27]),
                // The personal number's digit may be filler when the field is empty.
                check("personalNumber", two.substring(28, 42), two[42], fillerIsZero = true),
                check(
                    "composite",
                    two.substring(0, 10) + two.substring(13, 20) + two.substring(21, 43),
                    two[43],
                ),
            ),
            lines = lines,
        )
    }

    private fun td2(lines: List<String>): MrzData {
        val (one, two) = lines
        val names = splitNames(one.substring(5))
        return MrzData(
            format = MrzFormat.TD2,
            documentCode = fill(one.substring(0, 2)),
            issuingState = fill(one.substring(2, 5)),
            surname = names.first,
            givenNames = names.second,
            documentNumber = fill(two.substring(0, 9)),
            nationality = fill(two.substring(10, 13)),
            birthDate = two.substring(13, 19),
            sex = sex(two[20]),
            expiryDate = two.substring(21, 27),
            optionalData = fill(two.substring(28, 35)),
            checks = listOf(
                check("documentNumber", two.substring(0, 9), two[9]),
                check("birthDate", two.substring(13, 19), two[19]),
                check("expiryDate", two.substring(21, 27), two[27]),
                check("composite", two.substring(0, 10) + two.substring(13, 20) + two.substring(21, 35), two[35]),
            ),
            lines = lines,
        )
    }

    private fun td1(lines: List<String>): MrzData {
        val (one, two, three) = lines
        val names = splitNames(three)
        return MrzData(
            format = MrzFormat.TD1,
            documentCode = fill(one.substring(0, 2)),
            issuingState = fill(one.substring(2, 5)),
            surname = names.first,
            givenNames = names.second,
            documentNumber = fill(one.substring(5, 14)),
            nationality = fill(two.substring(15, 18)),
            birthDate = two.substring(0, 6),
            sex = sex(two[7]),
            expiryDate = two.substring(8, 14),
            optionalData = fill(one.substring(15, 30)) + fill(two.substring(18, 29)),
            checks = listOf(
                check("documentNumber", one.substring(5, 14), one[14]),
                check("birthDate", two.substring(0, 6), two[6]),
                check("expiryDate", two.substring(8, 14), two[14]),
                check(
                    "composite",
                    one.substring(5, 30) + two.substring(0, 7) + two.substring(8, 15) + two.substring(18, 29),
                    two[29],
                ),
            ),
            lines = lines,
        )
    }

    private fun check(name: String, field: String, digit: Char, fillerIsZero: Boolean = false): MrzCheck {
        val found = if (digit == '<' && fillerIsZero && field.all { it == '<' }) 0 else digit.digitToIntOrNull()
        return MrzCheck(name, checkDigit(field), found)
    }

    /** `SURNAME<<GIVEN<NAMES<<<<` into its two parts; `<` between words of one name is a space. */
    private fun splitNames(zone: String): Pair<String, String> {
        val parts = zone.trimEnd('<').split("<<", limit = 2)
        val surname = parts[0].replace('<', ' ').trim()
        val given = parts.getOrNull(1)?.replace('<', ' ')?.trim().orEmpty()
        return surname to given
    }

    /** A field with its filler turned into nothing: `ZE184226B<<<<<` is `ZE184226B`. */
    private fun fill(text: String): String = text.trimEnd('<').replace('<', ' ').trim()

    private fun sex(c: Char): String = when (c) {
        'M', 'F' -> c.toString()
        else -> "X"
    }
}
