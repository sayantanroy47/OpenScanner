// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.math.BigDecimal

class AcrobatRunnerTest {
    // --- format -----------------------------------------------------------------------------

    @Test
    fun `the number format call formats the value`() {
        assertThat(AcrobatRunner.format("AFNumber_Format(2, 0, 0, 0, \"\", true);", "1234.5"))
            .isEqualTo(ScriptOutcome.Ran("1,234.50"))
        assertThat(AcrobatRunner.format("AFNumber_Format(0, 1, 0, 0, \"\", true);", "1234.5"))
            .isEqualTo(ScriptOutcome.Ran("1235"))
    }

    @Test
    fun `the number format call with a currency and brackets`() {
        assertThat(AcrobatRunner.format("AFNumber_Format(2, 0, 2, 1, \"\$\", true);", "-5"))
            .isEqualTo(ScriptOutcome.Ran("(\$5.00)"))
    }

    @Test
    fun `the percent format call writes the number with a sign`() {
        assertThat(AcrobatRunner.format("AFPercent_Format(2, 0);", "15")).isEqualTo(ScriptOutcome.Ran("1,500.00%"))
        assertThat(AcrobatRunner.format("AFPercent_Format(2, 0);", "15%")).isEqualTo(ScriptOutcome.Ran("15.00%"))
    }

    @Test
    fun `the date format calls write the value in the named or indexed pattern`() {
        assertThat(AcrobatRunner.format("AFDate_FormatEx(\"mm/dd/yyyy\");", "3/4/2026")).isEqualTo(ScriptOutcome.Ran("03/04/2026"))
        // A numeric date in another pattern could be March or April, so it is left as typed (A12b-023); an ISO date cannot be misread.
        assertThat(AcrobatRunner.format("AFDate_Format(0);", "3/4/2026")).isEqualTo(ScriptOutcome.Ran("3/4/2026"))
        assertThat(AcrobatRunner.format("AFDate_Format(0);", "2026-03-04")).isEqualTo(ScriptOutcome.Ran("3/4"))
        assertThat(AcrobatRunner.format("AFDate_Format(9);", "2026-03-04")).isEqualTo(ScriptOutcome.Ran("March-26"))
        assertThat(AcrobatRunner.format("AFDate_Format(40);", "3/4/2026")).isEqualTo(ScriptOutcome.Ran("3/4/2026"))
    }

    @Test
    fun `the time format calls write the value in the named or indexed pattern`() {
        assertThat(AcrobatRunner.format("AFTime_FormatEx(\"HH:MM\");", "2:30 pm")).isEqualTo(ScriptOutcome.Ran("14:30"))
        assertThat(AcrobatRunner.format("AFTime_Format(1);", "14:30")).isEqualTo(ScriptOutcome.Ran("2:30 PM"))
        assertThat(AcrobatRunner.format("AFTime_Format(0);", "14:30")).isEqualTo(ScriptOutcome.Ran("14:30"))
    }

    @Test
    fun `the special format call writes the mask`() {
        assertThat(AcrobatRunner.format("AFSpecial_Format(2);", "5551234567")).isEqualTo(ScriptOutcome.Ran("(555) 123-4567"))
        assertThat(AcrobatRunner.format("AFSpecial_Format(3);", "123456789")).isEqualTo(ScriptOutcome.Ran("123-45-6789"))
        assertThat(AcrobatRunner.format("AFSpecial_Format(0);", "12345")).isEqualTo(ScriptOutcome.Ran("12345"))
    }

    @Test
    fun `a script with no format call is not run`() {
        assertThat(AcrobatRunner.format("AFNumber_Keystroke(2);", "1")).isEqualTo(ScriptOutcome.Unsupported)
        assertThat(AcrobatRunner.format("var x = 1;", "1")).isEqualTo(ScriptOutcome.Unsupported)
        assertThat(AcrobatRunner.format("AFFoo(1);", "1")).isEqualTo(ScriptOutcome.Unsupported)
    }

    @Test
    fun `the first format call of a script decides`() {
        assertThat(AcrobatRunner.format("AFPercent_Format(0, 0); AFNumber_Format(2);", "7%")).isEqualTo(ScriptOutcome.Ran("7%"))
    }

    // --- keystroke and commit ------------------------------------------------------------------

    @Test
    fun `the keystroke calls decide what may be typed`() {
        assertThat(AcrobatRunner.keystroke("AFNumber_Keystroke(2, 0, 0, 0, \"\", true);", "12.345"))
            .isEqualTo(ScriptOutcome.Ran(false))
        assertThat(AcrobatRunner.keystroke("AFNumber_Keystroke(2, 0, 0, 0, \"\", true);", "12.34"))
            .isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.keystroke("AFPercent_Keystroke(0, 0);", "15%")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.keystroke("AFDate_KeystrokeEx(\"mm/dd/yyyy\");", "03/0")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.keystroke("AFDate_Keystroke(2);", "03\$")).isEqualTo(ScriptOutcome.Ran(false))
        assertThat(AcrobatRunner.keystroke("AFTime_Keystroke(0);", "14:3")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.keystroke("AFSpecial_Keystroke(0);", "123456")).isEqualTo(ScriptOutcome.Ran(false))
    }

    @Test
    fun `a date keystroke with an unknown index is allowed, since there is no pattern to test it against`() {
        assertThat(AcrobatRunner.keystroke("AFDate_Keystroke(99);", "anything")).isEqualTo(ScriptOutcome.Ran(true))
    }

    @Test
    fun `a keystroke call the subset does not run is unsupported`() {
        assertThat(AcrobatRunner.keystroke("if (x) AFNumber_Keystroke(2);", "1")).isEqualTo(ScriptOutcome.Unsupported)
        assertThat(AcrobatRunner.keystroke("AFNumber_Format(2);", "1")).isEqualTo(ScriptOutcome.Unsupported)
    }

    @Test
    fun `a committed value is complete for its keystroke rule`() {
        assertThat(AcrobatRunner.commit("AFDate_KeystrokeEx(\"mm/dd/yyyy\");", "3/4/2026")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFDate_KeystrokeEx(\"mm/dd/yyyy\");", "3/4")).isEqualTo(ScriptOutcome.Ran(false))
        assertThat(AcrobatRunner.commit("AFDate_Keystroke(0);", "3/4")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFDate_Keystroke(99);", "3/4")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFTime_Keystroke(0);", "14:30")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFNumber_Keystroke(2, 0, 0, 0, \"\", true);", "12.5")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFNumber_Keystroke(2, 0, 0, 0, \"\", true);", "a")).isEqualTo(ScriptOutcome.Ran(false))
        assertThat(AcrobatRunner.commit("AFPercent_Keystroke(0, 0);", "15%")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFSpecial_Keystroke(2);", "5551234567")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFSpecial_Keystroke(2);", "555")).isEqualTo(ScriptOutcome.Ran(false))
    }

    @Test
    fun `an empty value is always committed`() {
        assertThat(AcrobatRunner.commit("AFSpecial_Keystroke(2);", "")).isEqualTo(ScriptOutcome.Ran(true))
        assertThat(AcrobatRunner.commit("AFDate_KeystrokeEx(\"mm/dd/yyyy\");", "")).isEqualTo(ScriptOutcome.Ran(true))
    }

    // --- calculate ---------------------------------------------------------------------------

    private fun calc(script: String, values: Map<String, String>): ScriptOutcome<String> =
        AcrobatRunner.calculate(script) { values[it] }

    @Test
    fun `SUM adds the numbers of the named fields`() {
        val values = mapOf("a" to "1,234.50", "b" to "10")
        assertThat(calc("AFSimple_Calculate(\"SUM\", new Array(\"a\", \"b\"));", values)).isEqualTo(ScriptOutcome.Ran("1244.5"))
    }

    @Test
    fun `AVG PRD MIN and MAX work over the same fields`() {
        val values = mapOf("a" to "1", "b" to "2")
        assertThat(calc("AFSimple_Calculate(\"AVG\", [\"a\", \"b\"]);", values)).isEqualTo(ScriptOutcome.Ran("1.5"))
        assertThat(calc("AFSimple_Calculate(\"PRD\", [\"a\", \"b\"]);", values)).isEqualTo(ScriptOutcome.Ran("2"))
        assertThat(calc("AFSimple_Calculate(\"MIN\", [\"a\", \"b\"]);", values)).isEqualTo(ScriptOutcome.Ran("1"))
        assertThat(calc("AFSimple_Calculate(\"MAX\", [\"a\", \"b\"]);", values)).isEqualTo(ScriptOutcome.Ran("2"))
    }

    @Test
    fun `a field with no number is left out of the calculation`() {
        val values = mapOf("a" to "", "b" to "n/a", "c" to "4")
        assertThat(calc("AFSimple_Calculate(\"SUM\", [\"a\", \"b\", \"c\"]);", values)).isEqualTo(ScriptOutcome.Ran("4"))
        assertThat(calc("AFSimple_Calculate(\"SUM\", [\"missing\"]);", values)).isEqualTo(ScriptOutcome.Ran("0"))
    }

    @Test
    fun `a calculation over no numbers is zero for each function`() {
        val values = emptyMap<String, String>()
        listOf("SUM", "AVG", "PRD", "MIN", "MAX").forEach { fn ->
            assertThat(calc("AFSimple_Calculate(\"$fn\", [\"x\"]);", values)).isEqualTo(ScriptOutcome.Ran("0"))
        }
    }

    @Test
    fun `an unknown calculation is unsupported`() {
        assertThat(calc("AFSimple_Calculate(\"MEDIAN\", [\"a\"]);", mapOf("a" to "1"))).isEqualTo(ScriptOutcome.Unsupported)
        assertThat(calc("AFSimple_Calculate(\"MEDIAN\", [\"a\"]);", emptyMap())).isEqualTo(ScriptOutcome.Unsupported)
        assertThat(calc("event.value = a + b;", mapOf("a" to "1"))).isEqualTo(ScriptOutcome.Unsupported)
    }

    @Test
    fun `a calculation keeps its decimals exactly, with no trailing zeros`() {
        val values = mapOf("a" to "0.1", "b" to "0.2")
        assertThat(calc("AFSimple_Calculate(\"SUM\", [\"a\", \"b\"]);", values)).isEqualTo(ScriptOutcome.Ran("0.3"))
        val average = (calc("AFSimple_Calculate(\"AVG\", [\"a\", \"b\", \"b\"]);", values) as ScriptOutcome.Ran).value
        assertThat(average).startsWith("0.16666666666666666")
        assertThat(BigDecimal(average).multiply(BigDecimal(3))).isGreaterThan(BigDecimal("0.4999999999"))
    }

    // --- support -----------------------------------------------------------------------------

    @Test
    fun `a script is supported when it calls a function the app runs`() {
        assertThat(AcrobatRunner.isSupported("AFNumber_Format(2);")).isTrue()
        assertThat(AcrobatRunner.isSupported("event.value = AFSimple_Calculate(\"SUM\", [\"a\"]);")).isTrue()
        assertThat(AcrobatRunner.isSupported("AFFoo(1);")).isFalse()
        assertThat(AcrobatRunner.isSupported("var x = AFNumber_Format(2);")).isFalse()
        assertThat(AcrobatRunner.isSupported("")).isFalse()
    }

    @Test
    fun `a function set by its name is the same set for the app`() {
        assertThat(AcrobatCalculation.SIMPLE_FUNCTIONS).containsExactly("SUM", "AVG", "PRD", "MIN", "MAX")
        assertThat(AcrobatRunner.CALCULATE_FUNCTION).isEqualTo("AFSimple_Calculate")
    }
}
