// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AcrobatScriptTest {
    private fun parsed(source: String): AcrobatCall {
        val calls = AcrobatScript.parse(source)
        assertThat(calls).isNotNull()
        assertThat(calls!!).hasSize(1)
        return calls.single()
    }

    @Test
    fun `a number format call reads its literal arguments`() {
        val call = parsed("AFNumber_Format(2, 0, 0, 0, \"\", true);")
        assertThat(call.function).isEqualTo("AFNumber_Format")
        assertThat(call.assignsValue).isFalse()
        assertThat(call.int(0, -1)).isEqualTo(2)
        assertThat(call.int(1, -1)).isEqualTo(0)
        assertThat(call.text(4, "x")).isEqualTo("")
        assertThat(call.flag(5, false)).isTrue()
    }

    @Test
    fun `single quotes and a currency symbol are read`() {
        val call = parsed("AFNumber_Format(2, 0, 0, 1, '€', false)")
        assertThat(call.text(4)).isEqualTo("€")
        assertThat(call.flag(5, true)).isFalse()
    }

    @Test
    fun `an assignment to event value is recognised`() {
        val call = parsed("event.value = AFSimple_Calculate(\"SUM\", new Array(\"Qty\", \"Price\"));")
        assertThat(call.assignsValue).isTrue()
        assertThat(call.function).isEqualTo("AFSimple_Calculate")
        assertThat(call.text(0)).isEqualTo("SUM")
        assertThat(call.texts(1)).containsExactly("Qty", "Price").inOrder()
    }

    @Test
    fun `a square bracket array of strings is read as well`() {
        val call = parsed("AFSimple_Calculate('AVG', ['a', 'b', 'c']);")
        assertThat(call.texts(1)).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `a negative and a decimal number keep their literal text`() {
        val call = parsed("AFNumber_Format(-2.5, 0.10);")
        assertThat(call.args[0]).isEqualTo(AcrobatArg.Num("-2.5"))
        assertThat(call.int(0, 9)).isEqualTo(-2)
        assertThat(call.args[1]).isEqualTo(AcrobatArg.Num("0.10"))
    }

    @Test
    fun `booleans and an empty argument list are read`() {
        assertThat(parsed("AFNumber_Keystroke(2, 0, 0, 0, \"\", true);").args[5]).isEqualTo(AcrobatArg.Flag(true))
        assertThat(parsed("AFNumber_Keystroke(false);").args[0]).isEqualTo(AcrobatArg.Flag(false))
        assertThat(parsed("AFPercent_Format();").args).isEmpty()
    }

    @Test
    fun `several calls on separate lines or after semicolons are read in order`() {
        val calls = AcrobatScript.parse("AFNumber_Format(2);\nAFPercent_Format(1, 0)\n")
        assertThat(calls).isNotNull()
        assertThat(calls!!.map { it.function }).containsExactly("AFNumber_Format", "AFPercent_Format").inOrder()
    }

    @Test
    fun `line and block comments are ignored`() {
        assertThat(parsed("// format it\nAFPercent_Format(2, 0); // done").function).isEqualTo("AFPercent_Format")
        assertThat(parsed("/* two\nlines */ AFDate_FormatEx(\"mm/dd/yyyy\")").text(0)).isEqualTo("mm/dd/yyyy")
    }

    @Test
    fun `a text argument keeps its escaped quote and newline`() {
        val call = parsed("AFSimple_Calculate(\"SUM\", [\"a\\\"b\"]);")
        assertThat(call.texts(1)).containsExactly("a\"b")
        val lines = parsed("AFNumber_Format(2, 0, 0, 0, \"x\\ny\", true);")
        assertThat(lines.text(4)).isEqualTo("x\ny")
    }

    @Test
    fun `a unicode or hex escape in a text argument names its character`() {
        assertThat(parsed("AFNumber_Format(2, 0, 0, 1, \"\\u20AC\", false);").text(4)).isEqualTo("€")
        assertThat(parsed("AFNumber_Format(2, 0, 0, 1, \"\\x24\", true);").text(4)).isEqualTo("$")
        // Not followed by enough hex digits, the escape is the letter itself, as before.
        assertThat(parsed("AFNumber_Format(2, 0, 0, 1, \"\\u12\", true);").text(4)).isEqualTo("u12")
    }

    @Test
    fun `anything outside the subset makes the whole script unsupported`() {
        val outside = listOf(
            "var total = AFNumber_Format(2);",
            "if (event.value > 0) AFNumber_Format(2);",
            "this.getField('a').value",
            "AFNumber_Format(2) + 1",
            "event.value = event.value * 2;",
            "AFNumber_Format(a, 0);",
            "AFNumber_Format(2, 0",
            "AFNumber_Format(\"unclosed);",
            "/* never closed AFNumber_Format(2);",
            "new Array(\"a\");",
            "AFNumber_Format(2); this.x = 1;",
            "event.rc = false;",
            "AFNumber_Format(2.);",
            "",
            "   ",
            "// only a comment",
        )
        outside.forEach { source ->
            assertThat(AcrobatScript.parse(source)).isNull()
        }
    }

    @Test
    fun `an unknown argument type is refused rather than read`() {
        assertThat(AcrobatScript.parse("AFNumber_Format(this.value);")).isNull()
        assertThat(AcrobatScript.parse("AFNumber_Format(null);")).isNull()
    }

    @Test
    fun `text and array arguments answer their defaults when they are the other kind`() {
        val call = parsed("AFNumber_Format(\"two\", 1);")
        assertThat(call.int(0, 7)).isEqualTo(7)
        assertThat(call.texts(0)).isEmpty()
        assertThat(call.flag(0, true)).isTrue()
        assertThat(call.text(9, "missing")).isEqualTo("missing")
    }
}
