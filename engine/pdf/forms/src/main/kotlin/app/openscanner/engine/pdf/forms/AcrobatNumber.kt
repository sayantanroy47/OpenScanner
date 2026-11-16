// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * How a number is written, as Acrobat's `AFNumber_Format` describes it (M4 4.1, FR-FRM-004).
 *
 * [separators] picks the grouping and the decimal mark: 0 is `1,234.56`, 1 is `1234.56`, 2 is `1.234,56` and 3 is `1234,56`.
 * [negative] picks how a negative number is shown: 0 and 1 are `-1234` (1 is red in Acrobat; the colour is not kept here, but the sign is,
 * so a negative amount never reads as positive, A12b-022), 2 and 3 are `(1234)` (3 is red). [currency] 1 shows [currencySymbol], before the number when [prependCurrency] and after it otherwise.
 */
data class NumberStyle(
    val decimals: Int = 2,
    val separators: Int = 0,
    val negative: Int = 0,
    val currency: Int = 0,
    val currencySymbol: String = "",
    val prependCurrency: Boolean = true,
) {
    val decimalMark: Char get() = if (separators == 2 || separators == 3) ',' else '.'

    /** The grouping mark, or null for the styles that show no grouping. */
    val groupingMark: Char? get() = when (separators) {
        0 -> ','
        2 -> '.'
        else -> null
    }

    val showsCurrency: Boolean get() = currency == 1 && currencySymbol.isNotEmpty()

    companion object {
        /** A style from the script's arguments, each clamped to the range Acrobat accepts rather than refused. */
        fun of(decimals: Int, separators: Int, negative: Int, currency: Int, symbol: String, prepend: Boolean): NumberStyle =
            NumberStyle(
                decimals = decimals.coerceIn(0, MAX_DECIMALS),
                separators = separators.coerceIn(0, 3),
                negative = negative.coerceIn(0, 3),
                currency = if (currency == 1) 1 else 0,
                currencySymbol = symbol,
                prependCurrency = prepend,
            )

        const val MAX_DECIMALS: Int = 8
    }
}

/** The number functions of the Acrobat subset: format, keystroke and percent (FR-FRM-004). Pure: the caller holds the text. */
object AcrobatNumber {
    /**
     * The number [value] written in [style]: rounded half away from zero to the style's decimals, grouped, with its sign and currency.
     * Zero is never negative after rounding.
     */
    fun format(value: BigDecimal, style: NumberStyle): String {
        val rounded = value.setScale(style.decimals, RoundingMode.HALF_UP)
        val negative = rounded.signum() < 0
        val plain = rounded.abs().toPlainString()
        val whole = plain.substringBefore('.')
        val fraction = if (style.decimals > 0) plain.substringAfter('.', "").padEnd(style.decimals, '0') else ""
        val grouped = style.groupingMark?.let { group(whole, it) } ?: whole
        val digits = if (style.decimals > 0) "$grouped${style.decimalMark}$fraction" else grouped
        val priced = when {
            !style.showsCurrency -> digits
            style.prependCurrency -> "${style.currencySymbol}$digits"
            else -> "$digits ${style.currencySymbol}"
        }
        if (!negative) return priced
        return when (style.negative) {
            2, 3 -> "($priced)"
            else -> "-$priced"
        }
    }

    /**
     * The text of a value formatted by `AFNumber_Format`. A value that is not a number is returned unchanged, and an empty value stays
     * empty: formatting never invents a number.
     */
    fun formatText(text: String, style: NumberStyle): String {
        val value = parse(text, style) ?: return text
        return format(value, style)
    }

    /**
     * Whether [candidate], the whole field text as it would be after a keystroke, is a number still being typed in [style] (`AFNumber_Keystroke`).
     * An empty field is allowed. A partial entry such as `-`, `1.` or `(` is allowed; a letter, a second decimal mark, a minus sign after
     * the first character, or more decimals than the style keeps is not.
     */
    fun acceptsKeystroke(candidate: String, style: NumberStyle): Boolean {
        if (candidate.isEmpty()) return true
        var text = candidate
        if (style.showsCurrency) text = text.replace(style.currencySymbol, "")
        text = text.replace(" ", "")
        var sawDecimal = false
        var fractionDigits = 0
        for ((index, c) in text.withIndex()) {
            when {
                c.isDigit() -> {
                    if (sawDecimal) fractionDigits++
                }

                c == style.decimalMark -> {
                    if (sawDecimal || style.decimals == 0) return false
                    sawDecimal = true
                }

                style.groupingMark != null && c == style.groupingMark && !sawDecimal -> {
                    Unit
                }

                c == '-' -> {
                    if (index != 0) return false
                }

                c == '(' -> {
                    if (index != 0) return false
                }

                c == ')' -> {
                    if (index != text.length - 1) return false
                }

                else -> {
                    return false
                }
            }
        }
        return fractionDigits <= style.decimals
    }

    /**
     * Reads the number a field holds: currency symbols, grouping and surrounding parentheses are taken away, a leading minus or
     * parentheses make it negative, and the decimal mark is the style's when one is given. Without a style the last of `.` and `,` is
     * taken as the decimal mark when both occur. Returns null when there is no number.
     */
    fun parse(text: String, style: NumberStyle? = null): BigDecimal? {
        var body = text.trim()
        if (body.isEmpty()) return null
        var negative = false
        if (body.startsWith("(") && body.endsWith(")")) {
            negative = true
            body = body.substring(1, body.length - 1).trim()
        }
        if (body.startsWith("-")) {
            negative = true
            body = body.substring(1).trim()
        }
        if (body.endsWith("%")) body = body.dropLast(1).trim()
        val symbols = listOfNotNull(style?.currencySymbol?.takeIf { it.isNotEmpty() }, "$", "€", "£", "¥")
        for (symbol in symbols) body = body.replace(symbol, "")
        body = body.replace(" ", "")
        if (body.startsWith("-")) {
            negative = !negative
            body = body.substring(1)
        }
        val normalised = normalise(body, style) ?: return null
        val value = runCatching { BigDecimal(normalised) }.getOrNull() ?: return null
        return if (negative) value.negate() else value
    }

    /**
     * Percent, as `AFPercent_Format` writes it (A12b-021): [value] is shown multiplied by one hundred, with [decimals] and the grouping of
     * [separators], then a percent sign. So 0.15 is `15%` and 15 is `1500%`. That is Acrobat's reading and PDFium's, so another reader
     * shows the same text for the same stored value.
     */
    fun formatPercent(value: BigDecimal, decimals: Int, separators: Int): String {
        val style = NumberStyle.of(decimals, separators, negative = 0, currency = 0, symbol = "", prepend = true)
        return format(value.movePointRight(2), style) + "%"
    }

    /**
     * The text of a percent field after `AFPercent_Format`. A value typed with a percent sign is the percent the person meant, so it is
     * stored divided by one hundred: `15%` is 0.15 and is shown as `15%` (A12b-021). A value typed without one is stored as it is, and so
     * is shown multiplied by one hundred, as Acrobat shows it. A value that is not a number is returned unchanged.
     */
    fun formatPercentText(text: String, decimals: Int, separators: Int): String {
        val style = NumberStyle.of(decimals, separators, negative = 0, currency = 0, symbol = "", prepend = true)
        val value = parse(text, style) ?: return text
        val stored = if (text.trim().endsWith("%")) value.movePointLeft(2) else value
        return formatPercent(stored, style.decimals, style.separators)
    }

    /** Whether [candidate] is a percent being typed: a number in [decimals] and [separators], with an optional percent sign at the end. */
    fun acceptsPercentKeystroke(candidate: String, decimals: Int, separators: Int): Boolean {
        val style = NumberStyle.of(decimals, separators, negative = 0, currency = 0, symbol = "", prepend = true)
        val body = candidate.trim().removeSuffix("%")
        if (candidate.contains('%') && !candidate.trim().endsWith("%")) return false
        return acceptsKeystroke(body, style)
    }

    private fun group(whole: String, mark: Char): String {
        val out = StringBuilder()
        for ((index, c) in whole.withIndex()) {
            if (index > 0 && (whole.length - index) % 3 == 0) out.append(mark)
            out.append(c)
        }
        return out.toString()
    }

    /** The unsigned body with marks read as the style says, as a plain decimal string; null when it is not a number. */
    private fun normalise(body: String, style: NumberStyle?): String? {
        if (body.isEmpty() || body.none { it.isDigit() }) return null
        val decimalMark: Char
        val groupingMark: Char?
        if (style != null) {
            decimalMark = style.decimalMark
            groupingMark = style.groupingMark
        } else {
            val lastDot = body.lastIndexOf('.')
            val lastComma = body.lastIndexOf(',')
            when {
                lastDot >= 0 && lastComma >= 0 -> {
                    decimalMark = if (lastDot > lastComma) '.' else ','
                    groupingMark = if (decimalMark == '.') ',' else '.'
                }

                body.count { it == '.' } > 1 -> {
                    decimalMark = ','
                    groupingMark = '.'
                }

                body.count { it == ',' } > 1 -> {
                    decimalMark = '.'
                    groupingMark = ','
                }

                else -> {
                    decimalMark = if (lastDot >= 0)
                        '.'
                    else if (lastComma >= 0)
                        ','
                    else
                        '.'
                    groupingMark = null
                }
            }
        }
        var text = if (groupingMark != null) body.replace(groupingMark.toString(), "") else body
        text = text.replace(decimalMark, '.')
        if (text.count { it == '.' } > 1) return null
        if (!text.all { it.isDigit() || it == '.' }) return null
        if (text.startsWith(".")) text = "0$text"
        if (text.endsWith(".")) text = text.dropLast(1)
        return text.takeIf { it.isNotEmpty() && it.any { c -> c.isDigit() } }
    }
}
