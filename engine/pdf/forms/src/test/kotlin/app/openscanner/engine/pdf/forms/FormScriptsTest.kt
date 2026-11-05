// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormScriptsTest {
    private var nextId = 1

    private fun field(
        name: String,
        value: String = "",
        keystroke: String? = null,
        format: String? = null,
        calculate: String? = null,
        type: FormFieldType = FormFieldType.TEXT,
    ) = PdfFormField(
        id = nextId++,
        page = 0,
        name = name,
        type = type,
        rect = PdfRect(0f, 0f, 100f, 12f),
        value = value,
        scripts = FormFieldScripts(keystroke = keystroke, format = format, calculate = calculate),
    )

    private val twoDecimals = "AFNumber_Format(2, 0, 0, 0, \"\", true);"
    private val typeTwoDecimals = "AFNumber_Keystroke(2, 0, 0, 0, \"\", true);"

    @Test
    fun `a keystroke rule decides what may be typed`() {
        val amount = field("amount", keystroke = typeTwoDecimals)
        val scripts = FormScripts(listOf(amount), emptyList())
        assertThat(scripts.acceptsKeystroke(amount, "12.34")).isTrue()
        assertThat(scripts.acceptsKeystroke(amount, "12.345")).isFalse()
        assertThat(scripts.acceptsCommit(amount, "12.3")).isTrue()
        assertThat(scripts.acceptsCommit(amount, "a")).isFalse()
    }

    @Test
    fun `a field with no keystroke rule accepts anything`() {
        val plain = field("plain")
        val scripts = FormScripts(listOf(plain), emptyList())
        assertThat(scripts.acceptsKeystroke(plain, "anything at all")).isTrue()
        assertThat(scripts.acceptsCommit(plain, "x")).isTrue()
    }

    @Test
    fun `a keystroke the subset does not run accepts the typing and is listed as unsupported`() {
        val odd = field("odd", keystroke = "if (event.willCommit) AFNumber_Keystroke(2);")
        val scripts = FormScripts(listOf(odd), emptyList())
        assertThat(scripts.acceptsKeystroke(odd, "abc")).isTrue()
        assertThat(scripts.unsupported.map { it.name }).containsExactly("odd")
    }

    @Test
    fun `the display text is the format rule's output, and the value is kept when there is none`() {
        val amount = field("amount", format = twoDecimals)
        val plain = field("plain")
        val scripts = FormScripts(listOf(amount, plain), emptyList())
        assertThat(scripts.displayText(amount, "1234.5")).isEqualTo("1,234.50")
        assertThat(scripts.displayText(plain, "1234.5")).isEqualTo("1234.5")
    }

    @Test
    fun `a supported script is not listed as unsupported`() {
        val fields = listOf(
            field("a", format = twoDecimals),
            field("b", calculate = "AFSimple_Calculate(\"SUM\", [\"a\"]);"),
            field("c", format = "var x = 1;"),
        )
        val scripts = FormScripts(fields, emptyList())
        assertThat(scripts.unsupported.map { it.name }).containsExactly("c")
    }

    @Test
    fun `calculations run in the order the form gives`() {
        val a = field("A", calculate = "AFSimple_Calculate(\"SUM\", [\"B\", \"C\"]);")
        val b = field("B", value = "2")
        val c = field("C", value = "3")
        val d = field("D", calculate = "AFSimple_Calculate(\"SUM\", [\"A\", \"B\"]);")
        val values = mapOf("A" to "", "B" to "2", "C" to "3", "D" to "")

        // D is named first, so it reads A before A has been calculated.
        val first = FormScripts(listOf(a, b, c, d), calculationOrder = listOf("D", "A"))
        assertThat(first.calculated.map { it.name }).containsExactly("D", "A").inOrder()
        assertThat(first.recalculate(values)).isEqualTo(mapOf("D" to "2", "A" to "5"))

        // With A first, D reads A's sum.
        val second = FormScripts(listOf(a, b, c, d), calculationOrder = listOf("A", "D"))
        assertThat(second.recalculate(values)).isEqualTo(mapOf("A" to "5", "D" to "7"))
    }

    @Test
    fun `a calculated field the order does not name runs after the named ones, in document order`() {
        val x = field("X", calculate = "AFSimple_Calculate(\"SUM\", [\"V\"]);")
        val y = field("Y", calculate = "AFSimple_Calculate(\"SUM\", [\"V\"]);")
        val z = field("Z", calculate = "AFSimple_Calculate(\"SUM\", [\"V\"]);")
        val scripts = FormScripts(listOf(x, y, z), calculationOrder = listOf("Z"))
        assertThat(scripts.calculated.map { it.name }).containsExactly("Z", "X", "Y").inOrder()
    }

    @Test
    fun `a calculation that names its own field reads the value before it is calculated`() {
        val total = field("total", value = "1", calculate = "AFSimple_Calculate(\"SUM\", [\"total\", \"part\"]);")
        val part = field("part", value = "4")
        val scripts = FormScripts(listOf(total, part), emptyList())
        assertThat(scripts.recalculate(mapOf("total" to "1", "part" to "4"))).isEqualTo(mapOf("total" to "5"))
    }

    @Test
    fun `a calculation whose value does not change reports nothing`() {
        val total = field("total", calculate = "AFSimple_Calculate(\"SUM\", [\"part\"]);")
        val part = field("part", value = "4")
        val scripts = FormScripts(listOf(total, part), emptyList())
        assertThat(scripts.recalculate(mapOf("total" to "4", "part" to "4"))).isEmpty()
    }

    @Test
    fun `a calculated value takes the target field's format`() {
        val total = field("total", format = twoDecimals, calculate = "AFSimple_Calculate(\"SUM\", [\"part\"]);")
        val part = field("part", value = "1234.5")
        val scripts = FormScripts(listOf(total, part), emptyList())
        assertThat(scripts.recalculate(mapOf("part" to "1234.5"))).isEqualTo(mapOf("total" to "1,234.50"))
    }

    @Test
    fun `a formatted number is summed in its own style, so 1,234 is 1234 and not 1 point 234`() {
        val qty = field("qty", value = "1,234", format = "AFNumber_Format(0, 0, 0, 0, \"\", true);")
        val extra = field("extra", value = "5")
        val total = field("total", calculate = "AFSimple_Calculate(\"SUM\", [\"qty\", \"extra\"]);")
        val scripts = FormScripts(listOf(qty, extra, total), emptyList())
        assertThat(scripts.recalculate(mapOf("qty" to "1,234", "extra" to "5"))).isEqualTo(mapOf("total" to "1239"))
    }

    @Test
    fun `a formatted field read in a European style sums in that style`() {
        val amount = field("amount", value = "1.234,5", format = "AFNumber_Format(1, 2, 0, 0, \"\", true);")
        val total = field("total", calculate = "AFSimple_Calculate(\"SUM\", [\"amount\"]);")
        val scripts = FormScripts(listOf(amount, total), emptyList())
        assertThat(scripts.recalculate(mapOf("amount" to "1.234,5"))).isEqualTo(mapOf("total" to "1234.5"))
    }

    @Test
    fun `a calculation the subset does not run changes nothing`() {
        val total = field("total", calculate = "total = a * b;")
        val scripts = FormScripts(listOf(total), emptyList())
        assertThat(scripts.recalculate(mapOf("total" to "3"))).isEmpty()
        assertThat(scripts.unsupported.map { it.name }).containsExactly("total")
    }

    @Test
    fun `a field with no calculation is not in the calculated list`() {
        val plain = field("plain", value = "1")
        val scripts = FormScripts(listOf(plain), listOf("plain"))
        assertThat(scripts.calculated).isEmpty()
        assertThat(scripts.recalculate(mapOf("plain" to "1"))).isEmpty()
    }

    @Test
    fun `a radio or check box is never a calculated field's operand by accident`() {
        val box = field("box", type = FormFieldType.CHECKBOX, value = "Yes")
        val total = field("total", calculate = "AFSimple_Calculate(\"SUM\", [\"box\"]);")
        val scripts = FormScripts(listOf(box, total), emptyList())
        assertThat(scripts.recalculate(mapOf("box" to "Yes"))).isEqualTo(mapOf("total" to "0"))
    }

    @Test
    fun `text in Latin, Greek or Cyrillic can be drawn, and other scripts cannot`() {
        assertThat(FormScripts.canDraw("Zoë Müller, Αθήνα, Москва")).isTrue()
        assertThat(FormScripts.canDraw("Price: 15 € – “quoted”")).isTrue()
        assertThat(FormScripts.canDraw("line one\nline two")).isTrue()
        assertThat(FormScripts.canDraw("张伟")).isFalse()
        assertThat(FormScripts.canDraw("नमस्ते")).isFalse()
        assertThat(FormScripts.canDraw("مرحبا")).isFalse()
        assertThat(FormScripts.canDraw("Łódź")).isFalse()
    }
}
