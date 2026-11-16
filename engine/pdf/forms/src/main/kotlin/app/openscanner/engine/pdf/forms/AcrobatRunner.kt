// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Runs the Acrobat `AF*` calls of a field's scripts (M4 4.1, FR-FRM-004). It is the one place that maps a function name to the code
 * that does it: a script is parsed by [AcrobatScript], then the first call of the kind asked for is run. A script with no such call, or
 * one outside the subset, is [ScriptOutcome.Unsupported] and changes nothing.
 */
object AcrobatRunner {
    private val FORMAT_FUNCTIONS = setOf(
        "AFNumber_Format",
        "AFPercent_Format",
        "AFDate_FormatEx",
        "AFDate_Format",
        "AFTime_FormatEx",
        "AFTime_Format",
        "AFSpecial_Format",
    )

    private val KEYSTROKE_FUNCTIONS = setOf(
        "AFNumber_Keystroke",
        "AFPercent_Keystroke",
        "AFDate_KeystrokeEx",
        "AFDate_Keystroke",
        "AFTime_Keystroke",
        "AFSpecial_Keystroke",
    )

    /** The calculation functions the subset runs. Other names are unsupported. */
    val CALCULATE_FUNCTION: String = "AFSimple_Calculate"

    private val DATE_FUNCTIONS = setOf("AFDate_FormatEx", "AFDate_Format", "AFDate_KeystrokeEx", "AFDate_Keystroke")

    /**
     * The date pattern a script writes its date in (FR-FRM-001): the text of `AFDate_FormatEx` or `AFDate_KeystrokeEx`, or the pattern an
     * index names in `AFDate_Format` or `AFDate_Keystroke`. Null when the script has no date call, or names no pattern this app knows.
     */
    fun datePattern(script: String): String? {
        val call = find(script) { it in DATE_FUNCTIONS } ?: return null
        return when (call.function) {
            "AFDate_FormatEx", "AFDate_KeystrokeEx" -> call.text(0).takeIf { it.isNotEmpty() }
            "AFDate_Format", "AFDate_Keystroke" -> AcrobatDateTime.dateFormat(call.int(0, -1))
            else -> null
        }
    }

    /**
     * The number style of [script]'s `AFNumber_Format` call, or null when the script has no such call. A calculation reads a formatted
     * field's text with this style, so `1,234` (no decimals, grouped) is 1234 and not the decimal 1.234.
     */
    fun numberStyleOf(script: String): NumberStyle? = find(script) { it == "AFNumber_Format" }?.let { numberStyle(it) }

    /** True when [script] is in the subset and calls at least one function the app runs. A script that is not is left unrun, and the form says so. */
    fun isSupported(script: String): Boolean =
        AcrobatScript.parse(script)?.any {
            it.function in FORMAT_FUNCTIONS || it.function in KEYSTROKE_FUNCTIONS ||
                it.function == CALCULATE_FUNCTION
        } ==
            true

    /** The text [value] takes when the script's format call runs on it. */
    fun format(script: String, value: String): ScriptOutcome<String> {
        val call = find(script) { it in FORMAT_FUNCTIONS } ?: return ScriptOutcome.Unsupported
        return ScriptOutcome.Ran(formatWith(call, value))
    }

    /** Whether [candidate] may be typed, as the script's keystroke call decides. */
    fun keystroke(script: String, candidate: String): ScriptOutcome<Boolean> {
        val call = find(script) { it in KEYSTROKE_FUNCTIONS } ?: return ScriptOutcome.Unsupported
        return ScriptOutcome.Ran(keystrokeWith(call, candidate))
    }

    /** Whether a committed [value] is complete for the script's keystroke call: a date is whole, a number parses, a special format is full. */
    fun commit(script: String, value: String): ScriptOutcome<Boolean> {
        if (value.isEmpty()) return ScriptOutcome.Ran(true)
        val call = find(script) { it in KEYSTROKE_FUNCTIONS } ?: return ScriptOutcome.Unsupported
        val complete = when (call.function) {
            "AFNumber_Keystroke" -> {
                AcrobatNumber.parse(value, numberStyle(call)) != null
            }

            "AFPercent_Keystroke" -> {
                AcrobatNumber.parse(value) != null
            }

            "AFDate_KeystrokeEx" -> {
                AcrobatDateTime.isComplete(value, call.text(0))
            }

            // An index with no pattern cannot be checked, so it is allowed, as the keystroke rule allows it: refusing a value
            // nobody can complete would leave the field unable to take one.
            "AFDate_Keystroke" -> {
                AcrobatDateTime.dateFormat(call.int(0, -1))?.let { AcrobatDateTime.isComplete(value, it) } ?: true
            }

            "AFTime_Keystroke" -> {
                AcrobatDateTime.timeFormat(call.int(0, -1))?.let { AcrobatDateTime.isComplete(value, it) } ?: true
            }

            "AFSpecial_Keystroke" -> {
                AcrobatSpecial.isComplete(value, call.int(0, -1))
            }

            else -> {
                false
            }
        }
        return ScriptOutcome.Ran(complete)
    }

    /**
     * The value a calculate script gives, from [lookup] (the current text of a field by its name). `AFSimple_Calculate` is the only
     * calculation the subset runs; its result is the plain number, which the field's own format then writes.
     */
    fun calculate(script: String, lookup: (String) -> String?): ScriptOutcome<String> {
        val call = find(script) { it == CALCULATE_FUNCTION } ?: return ScriptOutcome.Unsupported
        val values = call.texts(1).mapNotNull { name -> AcrobatNumber.parse(lookup(name).orEmpty()) }
        val result = AcrobatCalculation.simple(call.text(0), values) ?: return ScriptOutcome.Unsupported
        return ScriptOutcome.Ran(result.stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it })
    }

    private fun find(script: String, accept: (String) -> Boolean): AcrobatCall? =
        AcrobatScript.parse(script)?.firstOrNull { accept(it.function) }

    private fun numberStyle(call: AcrobatCall): NumberStyle = NumberStyle.of(
        decimals = call.int(0, 2),
        separators = call.int(1, 0),
        negative = call.int(2, 0),
        currency = call.int(3, 0),
        symbol = call.text(4, ""),
        prepend = call.flag(5, true),
    )

    private fun formatWith(call: AcrobatCall, value: String): String = when (call.function) {
        "AFNumber_Format" -> AcrobatNumber.formatText(value, numberStyle(call))

        "AFPercent_Format" -> AcrobatNumber.formatPercentText(
            value,
            call.int(0, 2).coerceIn(0, NumberStyle.MAX_DECIMALS),
            call.int(1, 0).coerceIn(0, 3),
        )

        "AFDate_FormatEx" -> AcrobatDateTime.formatDate(value, call.text(0))

        "AFDate_Format" -> AcrobatDateTime.dateFormat(call.int(0, -1))?.let { AcrobatDateTime.formatDate(value, it) } ?: value

        "AFTime_FormatEx" -> AcrobatDateTime.formatTime(value, call.text(0))

        "AFTime_Format" -> AcrobatDateTime.timeFormat(call.int(0, -1))?.let { AcrobatDateTime.formatTime(value, it) } ?: value

        "AFSpecial_Format" -> AcrobatSpecial.format(value, call.int(0, -1))

        else -> value
    }

    private fun keystrokeWith(call: AcrobatCall, candidate: String): Boolean = when (call.function) {
        "AFNumber_Keystroke" -> AcrobatNumber.acceptsKeystroke(candidate, numberStyle(call))

        "AFPercent_Keystroke" -> AcrobatNumber.acceptsPercentKeystroke(
            candidate,
            call.int(0, 2).coerceIn(0, NumberStyle.MAX_DECIMALS),
            call.int(1, 0).coerceIn(0, 3),
        )

        "AFDate_KeystrokeEx" -> AcrobatDateTime.acceptsKeystroke(candidate, call.text(0))

        "AFDate_Keystroke" -> AcrobatDateTime.dateFormat(call.int(0, -1))?.let { AcrobatDateTime.acceptsKeystroke(candidate, it) } ?: true

        "AFTime_Keystroke" -> AcrobatDateTime.timeFormat(call.int(0, -1))?.let { AcrobatDateTime.acceptsKeystroke(candidate, it) } ?: true

        "AFSpecial_Keystroke" -> AcrobatSpecial.acceptsKeystroke(candidate, call.int(0, -1))

        else -> true
    }
}

/** The calculation functions of `AFSimple_Calculate`: SUM, AVG, PRD, MIN and MAX over the numbers of the fields (M4 4.1, FR-FRM-004). */
object AcrobatCalculation {
    /**
     * The result of [function] over [values], or null when the function is not one of the five. An empty list gives zero for every
     * function, as Acrobat does for a calculation over fields with no numbers in them.
     */
    fun simple(function: String, values: List<BigDecimal>): BigDecimal? {
        if (values.isEmpty()) {
            return if (function in SIMPLE_FUNCTIONS) BigDecimal.ZERO else null
        }
        return when (function) {
            "SUM" -> values.fold(BigDecimal.ZERO) { sum, v -> sum.add(v) }

            "AVG" -> values.fold(BigDecimal.ZERO) { sum, v -> sum.add(v) }
                .divide(BigDecimal(values.size), MathContext(MATH_DIGITS, RoundingMode.HALF_UP))

            "PRD" -> values.fold(BigDecimal.ONE) { product, v -> product.multiply(v) }

            "MIN" -> values.minOrNull() ?: BigDecimal.ZERO

            "MAX" -> values.maxOrNull() ?: BigDecimal.ZERO

            else -> null
        }
    }

    val SIMPLE_FUNCTIONS: Set<String> = setOf("SUM", "AVG", "PRD", "MIN", "MAX")

    private const val MATH_DIGITS: Int = 20
}
