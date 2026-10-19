// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

/**
 * Bates numbers (FR-PDF-014): a fixed prefix, then a number that counts up from [start] and is written with at least [digits]
 * digits, so `ABC` + start 1 + 6 digits gives `ABC000001`. A number wider than [digits] is written in full rather than cut.
 */
data class BatesNumbering(val prefix: String, val start: Long, val digits: Int) {
    init {
        require(digits in MIN_DIGITS..MAX_DIGITS) { "a Bates number has $MIN_DIGITS to $MAX_DIGITS digits" }
        require(start >= 0) { "a Bates number starts at zero or above" }
        require(prefix.length <= MAX_PREFIX) { "a Bates prefix is at most $MAX_PREFIX characters" }
    }

    /** The label of the page at [index] (zero-based) in the output. */
    fun format(index: Int): String {
        require(index >= 0) { "a page index cannot be negative" }
        return prefix + (start + index).toString().padStart(digits, '0')
    }

    companion object {
        const val MIN_DIGITS = 1
        const val MAX_DIGITS = 12
        const val MAX_PREFIX = 40
    }
}

/** How an exhibit stamp counts: letters (A, B … Z, AA, AB …) or plain numbers (1, 2, 3 …). */
enum class ExhibitNumbering { LETTERS, NUMBERS }

/**
 * An exhibit stamp (FR-PDF-014): a fixed text such as `Exhibit ` or `Annexure P-` followed by the next label. The label of the page at
 * [index] counts from [start], which is zero-based for [ExhibitNumbering.LETTERS] (0 is `A`) and one-based for numbers (1 is `1`).
 */
data class ExhibitStamp(val prefix: String, val numbering: ExhibitNumbering, val start: Int = 0) {
    init {
        require(start >= 0) { "an exhibit numbering starts at zero or above" }
        require(prefix.length <= BatesNumbering.MAX_PREFIX) { "an exhibit prefix is at most ${BatesNumbering.MAX_PREFIX} characters" }
    }

    /** The stamp text of the page at [index] (zero-based) in the output. */
    fun format(index: Int): String {
        require(index >= 0) { "a page index cannot be negative" }
        val position = start + index
        val label = when (numbering) {
            ExhibitNumbering.LETTERS -> letters(position)
            ExhibitNumbering.NUMBERS -> (position + 1).toString()
        }
        return prefix + label
    }

    companion object {
        /** Spreadsheet-style letters for a zero-based position: 0 is A, 25 is Z, 26 is AA, 27 is AB, 702 is AAA. */
        fun letters(position: Int): String {
            require(position >= 0) { "a letter position cannot be negative" }
            val out = StringBuilder()
            var n = position + 1
            while (n > 0) {
                val rest = (n - 1) % ALPHABET
                out.append('A' + rest)
                n = (n - 1) / ALPHABET
            }
            return out.reverse().toString()
        }

        private const val ALPHABET = 26
    }
}
