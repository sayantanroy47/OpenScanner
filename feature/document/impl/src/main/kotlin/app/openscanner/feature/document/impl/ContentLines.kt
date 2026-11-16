// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

/**
 * The line rules vCard 3.0 (RFC 2426) and iCalendar (RFC 5545) share: how a text value is escaped, and how a long line is folded.
 *
 * - A text value escapes a backslash, a comma, a semicolon and a line break, so none of them is read as a separator.
 * - A content line is at most 75 octets; a longer one continues on the next line, which starts with one space. A continuation
 *   holds 74 more octets, so the line is still 75 with its space. A UTF-8 sequence is never split between two lines.
 * - Every line ends with CRLF, which both formats require.
 */
internal object ContentLines {
    /** The longest content line, in octets, before it is folded. */
    const val MAX_OCTETS = 75

    /** Escapes a text value: backslash, comma, semicolon, and a line break (CRLF, LF or CR) becomes `\n`. */
    fun escape(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            when (val character = text[index]) {
                '\\' -> {
                    out.append("\\\\")
                }

                ',' -> {
                    out.append("\\,")
                }

                ';' -> {
                    out.append("\\;")
                }

                '\n' -> {
                    out.append("\\n")
                }

                '\r' -> {
                    out.append("\\n")
                    // A CRLF is one line break, not two.
                    if (text.getOrNull(index + 1) == '\n') index++
                }

                else -> {
                    out.append(character)
                }
            }
            index++
        }
        return out.toString()
    }

    /** [line] folded to the octet limit: the first piece, then each continuation prefixed with one space. */
    fun fold(line: String): List<String> {
        val pieces = mutableListOf<String>()
        val current = StringBuilder()
        var octets = 0
        var limit = MAX_OCTETS
        var index = 0
        while (index < line.length) {
            val codePoint = line.codePointAt(index)
            val size = octetsOf(codePoint)
            if (octets + size > limit) {
                pieces += current.toString()
                current.setLength(0)
                octets = 0
                // The continuation's leading space is one of its 75 octets.
                limit = MAX_OCTETS - 1
            }
            current.appendCodePoint(codePoint)
            octets += size
            index += Character.charCount(codePoint)
        }
        pieces += current.toString()
        return pieces.mapIndexed { position, piece -> if (position == 0) piece else " $piece" }
    }

    /** Every content line of [lines], folded and ended with CRLF. */
    fun crlf(lines: List<String>): String {
        val out = StringBuilder()
        lines.forEach { line -> fold(line).forEach { piece -> out.append(piece).append("\r\n") } }
        return out.toString()
    }

    /** How many UTF-8 octets [codePoint] takes. */
    private fun octetsOf(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }
}
