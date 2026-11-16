// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

/**
 * A date and time, as far as a pattern names them. A field the pattern does not show is null: `mm/yy` has no day.
 * [hour] is the 24-hour hour, 0 to 23.
 */
data class DateFields(
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
    val hour: Int? = null,
    val minute: Int? = null,
    val second: Int? = null,
)

/**
 * The date and time functions of the Acrobat subset (M4 4.1, FR-FRM-004): `AFDate_FormatEx`, `AFDate_KeystrokeEx`, `AFDate_Format`,
 * `AFDate_Keystroke`, `AFTime_FormatEx`, `AFTime_Format` and `AFTime_Keystroke`.
 *
 * A pattern is written as Acrobat writes one: `mm` and `m` the month, `mmm` and `mmmm` its name, `dd` and `d` the day, `yyyy` and `yy`
 * the year, `HH` and `H` the 24-hour hour, `hh` and `h` the 12-hour hour, `MM` and `M` the minute, `ss` and `s` the second, `tt` AM or PM.
 * Anything else is written as it is. Two-digit years below 50 are 20xx, the rest 19xx.
 */
object AcrobatDateTime {
    /** The date patterns `AFDate_Format` and `AFDate_Keystroke` take by index, in Acrobat's order. */
    val DATE_FORMATS: List<String> = listOf(
        "m/d",
        "m/d/yy",
        "mm/dd/yy",
        "mm/yy",
        "d-mmm",
        "d-mmm-yy",
        "dd-mmm-yy",
        "yy-mm-dd",
        "mmm-yy",
        "mmmm-yy",
        "mmm d, yyyy",
        "mmmm d, yyyy",
        "m/d/yy h:MM tt",
        "m/d/yy HH:MM",
    )

    /** The time patterns `AFTime_Format` and `AFTime_Keystroke` take by index, in Acrobat's order. */
    val TIME_FORMATS: List<String> = listOf("HH:MM", "h:MM tt", "HH:MM:ss", "h:MM:ss tt")

    /**
     * The patterns a date is read with when its own pattern does not match it. Only the ways a date is written without guessing its order
     * are here: a numeric date such as `03/04/2026` could be March or April, so it is not read as another pattern (A12b-023). A value that
     * matches none of these is left as it was typed, and the form refuses it when it is committed.
     */
    private val FALLBACK_DATES: List<String> = listOf("yyyy-mm-dd", "mmmm d, yyyy", "d mmmm yyyy")
    private val FALLBACK_TIMES: List<String> = listOf("HH:MM:ss", "HH:MM", "h:MM tt", "h:MM:ss tt")

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    /** The pattern for a date index, or null when the index is not one of [DATE_FORMATS]. */
    fun dateFormat(index: Int): String? = DATE_FORMATS.getOrNull(index)

    /** The pattern for a time index, or null when the index is not one of [TIME_FORMATS]. */
    fun timeFormat(index: Int): String? = TIME_FORMATS.getOrNull(index)

    /** The text of a date in [pattern]. A value that does not read as a date (in the pattern or a common one) is returned unchanged. */
    fun formatDate(text: String, pattern: String): String = reformat(text, pattern, FALLBACK_DATES)

    /** The text of a time in [pattern], read the same way as [formatDate]. */
    fun formatTime(text: String, pattern: String): String = reformat(text, pattern, FALLBACK_TIMES)

    /** Whether [candidate], the field text while it is typed, could still become a value in [pattern]. */
    fun acceptsKeystroke(candidate: String, pattern: String): Boolean {
        if (candidate.length > MAX_LENGTH) return false
        val allowedLiterals = tokenize(pattern).filterIsInstance<Piece.Literal>().map { it.text }.joinToString("")
        return candidate.all { c ->
            c.isDigit() || c.isLetter() || c in ":/-,. " || c in allowedLiterals
        }
    }

    /** Whether [text] is a complete value in [pattern]: every field the pattern names is present, and each is in range. */
    fun isComplete(text: String, pattern: String): Boolean = parse(text, pattern) != null

    /** Reads [text] as [pattern] describes it, or returns null when it does not fit or a field is out of range. */
    fun parse(text: String, pattern: String): DateFields? {
        val pieces = tokenize(pattern)
        var at = 0
        var year: Int? = null
        var month: Int? = null
        var day: Int? = null
        var hour: Int? = null
        var minute: Int? = null
        var second: Int? = null
        var twelveHour = false
        var pm: Boolean? = null
        for (piece in pieces) {
            when (piece) {
                is Piece.Literal -> {
                    if (!text.regionMatches(at, piece.text, 0, piece.text.length, ignoreCase = true)) return null
                    at += piece.text.length
                }

                is Piece.Field -> {
                    when (piece.kind) {
                        "mmmm", "mmm" -> {
                            val found = matchMonth(text, at, full = piece.kind == "mmmm") ?: return null
                            month = found.first
                            at += found.second
                        }

                        "tt" -> {
                            val marker = text.substring(at).take(2).uppercase()
                            if (marker != "AM" && marker != "PM") return null
                            pm = marker == "PM"
                            at += 2
                        }

                        else -> {
                            val width = if (piece.kind == "yyyy")
                                4
                            else if (piece.kind == "yy")
                                2
                            else
                                2
                            val minDigits = if (piece.kind == "yyyy" || piece.kind == "yy") width else 1
                            val digits = readDigits(text, at, minDigits, width) ?: return null
                            at += digits.second
                            val value = digits.first
                            when (piece.kind) {
                                "mm", "m" -> {
                                    month = value
                                }

                                "dd", "d" -> {
                                    day = value
                                }

                                "yyyy" -> {
                                    year = value
                                }

                                "yy" -> {
                                    year = if (value < 50) 2000 + value else 1900 + value
                                }

                                "HH", "H" -> {
                                    hour = value
                                }

                                "hh", "h" -> {
                                    twelveHour = true
                                    hour = value
                                }

                                "MM", "M" -> {
                                    minute = value
                                }

                                "ss", "s" -> {
                                    second = value
                                }
                            }
                        }
                    }
                }
            }
        }
        if (at != text.length) return null
        if (twelveHour) {
            val shown = hour ?: return null
            if (shown !in 1..12) return null
            val marker = pm ?: return null
            hour = (shown % 12) + (if (marker) 12 else 0)
        }
        if (month != null && month !in 1..12) return null
        if (day != null) {
            val m = month
            val limit = if (m == null) 31 else daysIn(m, year ?: LEAP_YEAR)
            if (day !in 1..limit) return null
        }
        if (hour != null && hour !in 0..23) return null
        if (minute != null && minute !in 0..59) return null
        if (second != null && second !in 0..59) return null
        return DateFields(year = year, month = month, day = day, hour = hour, minute = minute, second = second)
    }

    /** [fields] written in [pattern], or null when the pattern names a field the value does not have. */
    fun render(fields: DateFields, pattern: String): String? {
        val out = StringBuilder()
        for (piece in tokenize(pattern)) {
            when (piece) {
                is Piece.Literal -> out.append(piece.text)
                is Piece.Field -> out.append(renderField(fields, piece.kind) ?: return null)
            }
        }
        return out.toString()
    }

    private fun reformat(text: String, pattern: String, fallbacks: List<String>): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return text
        val fields = (listOf(pattern) + fallbacks).asSequence().mapNotNull { parse(trimmed, it) }.firstOrNull()
            ?: return text
        return render(fields, pattern) ?: text
    }

    private fun renderField(fields: DateFields, kind: String): String? = when (kind) {
        "mmmm" -> fields.month?.let { MONTHS[it - 1] }
        "mmm" -> fields.month?.let { MONTHS[it - 1].take(3) }
        "mm" -> fields.month?.let { pad(it, 2) }
        "m" -> fields.month?.toString()
        "dd" -> fields.day?.let { pad(it, 2) }
        "d" -> fields.day?.toString()
        "yyyy" -> fields.year?.let { pad(it, 4) }
        "yy" -> fields.year?.let { pad(it % 100, 2) }
        "HH" -> fields.hour?.let { pad(it, 2) }
        "H" -> fields.hour?.toString()
        "hh" -> fields.hour?.let { pad(twelve(it), 2) }
        "h" -> fields.hour?.let { twelve(it).toString() }
        "MM" -> fields.minute?.let { pad(it, 2) }
        "M" -> fields.minute?.toString()
        "ss" -> fields.second?.let { pad(it, 2) }
        "s" -> fields.second?.toString()
        "tt" -> fields.hour?.let { if (it >= 12) "PM" else "AM" }
        else -> null
    }

    private fun twelve(hour: Int): Int = if (hour % 12 == 0) 12 else hour % 12

    private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

    /** Reads between [min] and [max] digits at [at]: the greediest run that fits, not longer than [max]. Returns the value and its length. */
    private fun readDigits(text: String, at: Int, min: Int, max: Int): Pair<Int, Int>? {
        var length = 0
        while (length < max && at + length < text.length && text[at + length].isDigit()) length++
        if (length < min) return null
        return text.substring(at, at + length).toInt() to length
    }

    /** The month whose name starts at [at], and the length of the name read. */
    private fun matchMonth(text: String, at: Int, full: Boolean): Pair<Int, Int>? {
        MONTHS.forEachIndexed { index, name ->
            val shown = if (full) name else name.take(3)
            if (text.regionMatches(at, shown, 0, shown.length, ignoreCase = true)) return (index + 1) to shown.length
        }
        return null
    }

    private fun daysIn(month: Int, year: Int): Int = when (month) {
        2 -> if (isLeap(year)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    private fun isLeap(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    private sealed interface Piece {
        data class Literal(val text: String) : Piece

        data class Field(val kind: String) : Piece
    }

    /** Splits a pattern into its fields and the literal text between them, longest field names first. */
    private fun tokenize(pattern: String): List<Piece> {
        val pieces = ArrayList<Piece>()
        val literal = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val kind = FIELD_KINDS.firstOrNull { pattern.startsWith(it, i) }
            if (kind != null) {
                if (literal.isNotEmpty()) {
                    pieces += Piece.Literal(literal.toString())
                    literal.clear()
                }
                pieces += Piece.Field(kind)
                i += kind.length
            } else {
                literal.append(pattern[i])
                i++
            }
        }
        if (literal.isNotEmpty()) pieces += Piece.Literal(literal.toString())
        return pieces
    }

    private val FIELD_KINDS = listOf(
        "mmmm", "yyyy", "mmm", "mm", "dd", "yy", "HH", "hh", "MM", "ss", "tt", "m", "d", "H", "h", "M", "s",
    )

    /** The longest value a typed date or time may be. */
    private const val MAX_LENGTH: Int = 40

    private const val LEAP_YEAR: Int = 2000
}
