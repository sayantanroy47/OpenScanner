// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

/**
 * How a page label's number is written, as the PDF `/PageLabels` dictionary's `/S` names it (ISO 32000 §12.4.2).
 * [code] is the value the native writer takes: the same letter the specification uses, or 0 for no numbering.
 */
enum class PageLabelStyle(val code: Int) {
    /** Only the prefix, with no number: a cover or a blank page labelled "Cover". */
    NONE(0),
    DECIMAL('D'.code),
    ROMAN_UPPER('R'.code),
    ROMAN_LOWER('r'.code),
    ALPHA_UPPER('A'.code),
    ALPHA_LOWER('a'.code),
    ;

    companion object {
        fun fromCode(code: Int): PageLabelStyle = entries.firstOrNull { it.code == code } ?: DECIMAL
    }
}

/**
 * A run of pages that share a label style (FR-PDF-022). The run starts at [startPage] (zero-based) and goes on until the next
 * run starts. Its first page is labelled [firstNumber] (1 or more), and each page after it counts up by one, with [prefix]
 * in front of the number: `Appendix A-3`, `iv`, `Cover`.
 */
data class PageLabelRange(
    val startPage: Int,
    val style: PageLabelStyle,
    val prefix: String = "",
    val firstNumber: Int = 1,
) {
    init {
        require(startPage >= 0) { "A label range starts on a page that exists" }
        require(firstNumber >= 1) { "A label range numbers from 1 or more" }
    }
}

/**
 * Page labels: the text printed on a page's number, which is not always the page's position (FR-PDF-022).
 *
 * Formatting is here so a preview and the written file agree; the native layer only stores what this decides.
 */
object PageLabels {
    /** The largest number written as a roman numeral; the notation has no standard form beyond it. */
    private const val LARGEST_ROMAN = 3999

    /** The longest letter label drawn as letters: ZZZ...Z of this many is page 26 x this. */
    private const val MAX_ALPHA_REPEAT = 10

    /** The number [value] (1 or more) in [style], without a prefix. Roman numerals stop at 3999; beyond that, decimal. */
    fun format(style: PageLabelStyle, value: Int): String {
        require(value >= 1) { "A page label number is 1 or more" }
        return when (style) {
            PageLabelStyle.NONE -> ""
            PageLabelStyle.DECIMAL -> value.toString()
            PageLabelStyle.ROMAN_UPPER -> roman(value)?.uppercase() ?: value.toString()
            PageLabelStyle.ROMAN_LOWER -> roman(value)?.lowercase() ?: value.toString()
            PageLabelStyle.ALPHA_UPPER -> alpha(value)
            PageLabelStyle.ALPHA_LOWER -> alpha(value).lowercase()
        }
    }

    /**
     * The label of page [index] (zero-based) under [ranges], which must be normalised (see [normalise]). A page before the
     * first range is numbered in decimal from 1.
     */
    fun labelOf(index: Int, ranges: List<PageLabelRange>): String {
        require(index >= 0) { "A page index is zero or more" }
        val range = ranges.lastOrNull { it.startPage <= index }
            ?: return (index + 1).toString()
        // In Long: a file's own /St can be near Int.MAX_VALUE, and the sum would wrap to a negative number (A4a-008).
        val value = range.firstNumber.toLong() + (index - range.startPage)
        if (value > Int.MAX_VALUE) return range.prefix + value.toString()
        return range.prefix + format(range.style, value.toInt())
    }

    /** The labels of every page of a document of [pageCount] pages, in page order. */
    fun labels(pageCount: Int, ranges: List<PageLabelRange>): List<String> {
        val normal = normalise(ranges, pageCount)
        return (0 until pageCount).map { labelOf(it, normal) }
    }

    /**
     * The ranges as the file will hold them: those that start past the last page are dropped, a range that starts on a page
     * another one also starts on is replaced by the later one, the list is sorted by start, and a document whose first range
     * does not begin on page 0 gets a decimal range from 1 there, so every page has a label rule.
     */
    fun normalise(ranges: List<PageLabelRange>, pageCount: Int): List<PageLabelRange> {
        val byStart = LinkedHashMap<Int, PageLabelRange>()
        ranges.filter { it.startPage < pageCount }.sortedBy { it.startPage }.forEach { byStart[it.startPage] = it }
        val result = byStart.values.toMutableList()
        if (result.isEmpty() || result.first().startPage != 0) {
            result.add(0, PageLabelRange(0, PageLabelStyle.DECIMAL))
        }
        return result
    }

    private fun alpha(value: Int): String {
        // A, B ... Z, then AA, BB ... ZZ, then AAA: the letter is the page's place in the cycle, the repeat its turn round.
        val letter = 'A' + (value - 1) % 26
        val repeat = (value - 1) / 26 + 1
        // A file can start its letters at any number; past a label anyone could read, the number itself is shown rather than a
        // string of millions of letters (A4a-008).
        if (repeat > MAX_ALPHA_REPEAT) return value.toString()
        return letter.toString().repeat(repeat)
    }

    private fun roman(value: Int): String? {
        if (value > LARGEST_ROMAN) return null
        val symbols = listOf(
            1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
            50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
        )
        var rest = value
        val out = StringBuilder()
        for ((amount, symbol) in symbols) {
            while (rest >= amount) {
                out.append(symbol)
                rest -= amount
            }
        }
        return out.toString()
    }
}
