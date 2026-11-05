// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.math.BigDecimal

class AcrobatNumberTest {
    private fun style(
        decimals: Int = 2,
        separators: Int = 0,
        negative: Int = 0,
        currency: Int = 0,
        symbol: String = "",
        prepend: Boolean = true,
    ) = NumberStyle.of(decimals, separators, negative, currency, symbol, prepend)

    private fun dec(text: String) = BigDecimal(text)

    // --- format: separators -----------------------------------------------------------------

    @Test
    fun `style 0 groups thousands with a comma and writes a point`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(separators = 0))).isEqualTo("1,234.50")
    }

    @Test
    fun `style 1 writes no grouping and a point`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(separators = 1))).isEqualTo("1234.50")
    }

    @Test
    fun `style 2 groups with a point and writes a comma`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(separators = 2))).isEqualTo("1.234,50")
    }

    @Test
    fun `style 3 writes a comma and no grouping`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(separators = 3))).isEqualTo("1234,50")
    }

    @Test
    fun `a million is grouped every three digits`() {
        assertThat(AcrobatNumber.format(dec("1000000"), style(decimals = 0))).isEqualTo("1,000,000")
        assertThat(AcrobatNumber.format(dec("999"), style(decimals = 0))).isEqualTo("999")
        assertThat(AcrobatNumber.format(dec("1000"), style(decimals = 0))).isEqualTo("1,000")
    }

    // --- format: decimals and rounding -----------------------------------------------------

    @Test
    fun `zero decimals rounds half away from zero`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(decimals = 0))).isEqualTo("1,235")
        assertThat(AcrobatNumber.format(dec("1234.4"), style(decimals = 0))).isEqualTo("1,234")
        assertThat(AcrobatNumber.format(dec("2.5"), style(decimals = 0))).isEqualTo("3")
    }

    @Test
    fun `the decimals are padded with zeros`() {
        assertThat(AcrobatNumber.format(dec("1"), style(decimals = 3, separators = 1))).isEqualTo("1.000")
        assertThat(AcrobatNumber.format(dec("0"), style(decimals = 2))).isEqualTo("0.00")
    }

    @Test
    fun `a value at the half is rounded up in magnitude`() {
        assertThat(AcrobatNumber.format(dec("0.005"), style(decimals = 2, separators = 1))).isEqualTo("0.01")
        assertThat(AcrobatNumber.format(dec("2.345"), style(decimals = 2, separators = 1))).isEqualTo("2.35")
        assertThat(AcrobatNumber.format(dec("-2.345"), style(decimals = 2, separators = 1))).isEqualTo("-2.35")
    }

    @Test
    fun `a value that rounds to zero is not negative`() {
        assertThat(AcrobatNumber.format(dec("-0.4"), style(decimals = 0, negative = 2))).isEqualTo("0")
        assertThat(AcrobatNumber.format(dec("-0.001"), style(decimals = 2, separators = 1))).isEqualTo("0.00")
    }

    @Test
    fun `eight decimals are the most a style keeps`() {
        assertThat(NumberStyle.of(20, 0, 0, 0, "", true).decimals).isEqualTo(8)
        assertThat(NumberStyle.of(-3, 0, 0, 0, "", true).decimals).isEqualTo(0)
    }

    // --- format: negatives and currency ----------------------------------------------------

    @Test
    fun `negative style 0 writes a minus sign`() {
        assertThat(AcrobatNumber.format(dec("-1234.5"), style(negative = 0))).isEqualTo("-1,234.50")
    }

    @Test
    fun `negative style 1 keeps the minus sign, so a negative amount never reads as positive`() {
        assertThat(AcrobatNumber.format(dec("-1234.5"), style(negative = 1))).isEqualTo("-1,234.50")
    }

    @Test
    fun `negative styles 2 and 3 write brackets`() {
        assertThat(AcrobatNumber.format(dec("-1234.5"), style(negative = 2))).isEqualTo("(1,234.50)")
        assertThat(AcrobatNumber.format(dec("-1234.5"), style(negative = 3))).isEqualTo("(1,234.50)")
    }

    @Test
    fun `a currency symbol is written before the number when it is prepended`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(currency = 1, symbol = "$", prepend = true)))
            .isEqualTo("\$1,234.50")
    }

    @Test
    fun `a currency symbol follows the number when it is not prepended`() {
        assertThat(AcrobatNumber.format(dec("1234.5"), style(currency = 1, symbol = "€", prepend = false)))
            .isEqualTo("1,234.50 €")
    }

    @Test
    fun `the sign comes before a prepended currency and inside brackets`() {
        assertThat(AcrobatNumber.format(dec("-5"), style(currency = 1, symbol = "$", negative = 0))).isEqualTo("-\$5.00")
        assertThat(AcrobatNumber.format(dec("-5"), style(currency = 1, symbol = "$", negative = 2))).isEqualTo("(\$5.00)")
    }

    @Test
    fun `a currency with no symbol is no currency`() {
        assertThat(AcrobatNumber.format(dec("5"), style(currency = 1, symbol = ""))).isEqualTo("5.00")
        assertThat(AcrobatNumber.format(dec("5"), style(currency = 0, symbol = "$"))).isEqualTo("5.00")
    }

    // --- formatText -------------------------------------------------------------------------

    @Test
    fun `formatText writes a typed number in the style`() {
        assertThat(AcrobatNumber.formatText("1234.5", style())).isEqualTo("1,234.50")
        assertThat(AcrobatNumber.formatText("12", style(decimals = 0))).isEqualTo("12")
    }

    @Test
    fun `formatText keeps an empty field empty and an unreadable one as typed`() {
        assertThat(AcrobatNumber.formatText("", style())).isEqualTo("")
        assertThat(AcrobatNumber.formatText("abc", style())).isEqualTo("abc")
        assertThat(AcrobatNumber.formatText("-", style())).isEqualTo("-")
    }

    @Test
    fun `formatText reads a number already in the style's marks`() {
        assertThat(AcrobatNumber.formatText("1,234.5", style(separators = 0))).isEqualTo("1,234.50")
        assertThat(AcrobatNumber.formatText("1.234,5", style(separators = 2))).isEqualTo("1.234,50")
    }

    @Test
    fun `formatText reads brackets and a leading minus as negative`() {
        assertThat(AcrobatNumber.formatText("(12.5)", style())).isEqualTo("-12.50")
        assertThat(AcrobatNumber.formatText("-12.5", style(negative = 2))).isEqualTo("(12.50)")
    }

    @Test
    fun `formatText takes away a currency symbol it is given`() {
        assertThat(AcrobatNumber.formatText("-\$12", style(currency = 1, symbol = "$"))).isEqualTo("-\$12.00")
    }

    // --- keystroke --------------------------------------------------------------------------

    @Test
    fun `an empty field and a whole number are typed`() {
        assertThat(AcrobatNumber.acceptsKeystroke("", style())).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("12", style())).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("0", style())).isTrue()
    }

    @Test
    fun `a decimal is typed up to the style's decimals`() {
        assertThat(AcrobatNumber.acceptsKeystroke("12.5", style(decimals = 2))).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("12.50", style(decimals = 2))).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("12.505", style(decimals = 2))).isFalse()
    }

    @Test
    fun `a partial entry is allowed`() {
        assertThat(AcrobatNumber.acceptsKeystroke("-", style())).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("1.", style())).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke(".", style())).isTrue()
    }

    @Test
    fun `a letter, a second decimal mark and a late minus are refused`() {
        assertThat(AcrobatNumber.acceptsKeystroke("a", style())).isFalse()
        assertThat(AcrobatNumber.acceptsKeystroke("1.2.3", style())).isFalse()
        assertThat(AcrobatNumber.acceptsKeystroke("1-", style())).isFalse()
        assertThat(AcrobatNumber.acceptsKeystroke("1 2 3x", style())).isFalse()
    }

    @Test
    fun `a style with no decimals refuses a decimal mark`() {
        assertThat(AcrobatNumber.acceptsKeystroke("12.5", style(decimals = 0))).isFalse()
        assertThat(AcrobatNumber.acceptsKeystroke("12", style(decimals = 0))).isTrue()
    }

    @Test
    fun `grouping marks are typed before the decimal`() {
        assertThat(AcrobatNumber.acceptsKeystroke("1,234", style(separators = 0))).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("1,234.56", style(separators = 0))).isTrue()
    }

    @Test
    fun `a currency symbol is typed as well as the number`() {
        assertThat(AcrobatNumber.acceptsKeystroke("\$12", style(currency = 1, symbol = "$"))).isTrue()
        assertThat(AcrobatNumber.acceptsKeystroke("£12", style(currency = 1, symbol = "$"))).isFalse()
    }

    // --- parse ------------------------------------------------------------------------------

    @Test
    fun `parse reads both marks from the text when no style is given`() {
        assertThat(AcrobatNumber.parse("1,234.50")!!.compareTo(dec("1234.5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("1.234,50")!!.compareTo(dec("1234.5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("1.234.567")!!.compareTo(dec("1234567"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("1,234,567")!!.compareTo(dec("1234567"))).isEqualTo(0)
    }

    @Test
    fun `a single mark with no style is the decimal mark`() {
        assertThat(AcrobatNumber.parse("1,5")!!.compareTo(dec("1.5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("1.5")!!.compareTo(dec("1.5"))).isEqualTo(0)
    }

    @Test
    fun `parse takes away a currency symbol, a percent sign and spaces`() {
        assertThat(AcrobatNumber.parse("€ 12")!!.compareTo(dec("12"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("\$1 000")!!.compareTo(dec("1000"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("12%")!!.compareTo(dec("12"))).isEqualTo(0)
    }

    @Test
    fun `parse reads brackets and a minus as negative`() {
        assertThat(AcrobatNumber.parse("(5)")!!.compareTo(dec("-5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("-5")!!.compareTo(dec("-5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("-\$5", style(currency = 1, symbol = "$"))!!.compareTo(dec("-5"))).isEqualTo(0)
    }

    @Test
    fun `parse reads a leading point as zero`() {
        assertThat(AcrobatNumber.parse(".5")!!.compareTo(dec("0.5"))).isEqualTo(0)
    }

    @Test
    fun `parse returns null when there is no number`() {
        listOf("", "   ", "abc", "-", ".", "()").forEach { text ->
            assertThat(AcrobatNumber.parse(text)).isNull()
        }
    }

    @Test
    fun `a style's own marks are read as the style says`() {
        assertThat(AcrobatNumber.parse("1.234,5", style(separators = 2))!!.compareTo(dec("1234.5"))).isEqualTo(0)
        assertThat(AcrobatNumber.parse("1,234.5", style(separators = 0))!!.compareTo(dec("1234.5"))).isEqualTo(0)
    }

    // --- percent ----------------------------------------------------------------------------

    @Test
    fun `a percent shows the stored value multiplied by one hundred, with a sign`() {
        assertThat(AcrobatNumber.formatPercent(dec("0.15"), decimals = 0, separators = 0)).isEqualTo("15%")
        assertThat(AcrobatNumber.formatPercent(dec("0.15"), decimals = 2, separators = 0)).isEqualTo("15.00%")
        assertThat(AcrobatNumber.formatPercent(dec("15"), decimals = 0, separators = 0)).isEqualTo("1,500%")
        assertThat(AcrobatNumber.formatPercent(dec("12.345"), decimals = 1, separators = 0)).isEqualTo("1,234.5%")
    }

    @Test
    fun `a percent rounds to its decimals`() {
        assertThat(AcrobatNumber.formatPercent(dec("0.00125"), decimals = 2, separators = 0)).isEqualTo("0.13%")
    }

    @Test
    fun `formatPercentText reads a typed percent as a fraction, and leaves an unreadable text as typed`() {
        // Typed with a sign, 15% is stored as 0.15 and shown as 15%; typed without one, 15 is shown as 1500%, as Acrobat shows it.
        assertThat(AcrobatNumber.formatPercentText("15%", decimals = 0, separators = 0)).isEqualTo("15%")
        assertThat(AcrobatNumber.formatPercentText("15", decimals = 2, separators = 0)).isEqualTo("1,500.00%")
        // Shown text is read again to the same text, so a value formatted twice is not changed.
        assertThat(AcrobatNumber.formatPercentText("1,500.00%", decimals = 2, separators = 0)).isEqualTo("1,500.00%")
        assertThat(AcrobatNumber.formatPercentText("n/a", decimals = 0, separators = 0)).isEqualTo("n/a")
    }

    @Test
    fun `a percent keystroke takes one sign at the end`() {
        assertThat(AcrobatNumber.acceptsPercentKeystroke("15", decimals = 0, separators = 0)).isTrue()
        assertThat(AcrobatNumber.acceptsPercentKeystroke("15%", decimals = 0, separators = 0)).isTrue()
        assertThat(AcrobatNumber.acceptsPercentKeystroke("15%%", decimals = 0, separators = 0)).isFalse()
        assertThat(AcrobatNumber.acceptsPercentKeystroke("15%5", decimals = 0, separators = 0)).isFalse()
        assertThat(AcrobatNumber.acceptsPercentKeystroke("1.5", decimals = 0, separators = 0)).isFalse()
    }
}
