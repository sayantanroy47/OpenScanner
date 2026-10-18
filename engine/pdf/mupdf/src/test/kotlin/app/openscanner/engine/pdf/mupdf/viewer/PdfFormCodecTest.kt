// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The widget arrays the native layer returns, turned into fields: every type, every odd value the codec must survive. */
class PdfFormCodecTest {
    private fun raw(
        id: Int? = 12,
        type: Int = 7,
        name: String = "Name",
        value: String = "",
        flags: Int = 0,
        maxLength: Int = 0,
        tooltip: String = "",
        scripts: Array<ByteArray?> = arrayOfNulls(4),
        checked: Boolean = false,
        onState: String = "",
        options: Array<Any?> = arrayOf(),
        exports: Array<Any?> = arrayOf(),
        selected: Array<Any?> = arrayOf(),
        rect: FloatArray? = floatArrayOf(10f, 20f, 110f, 40f),
        signed: Boolean = false,
        hasAppearance: Boolean = true,
    ): Array<Any?> {
        val c = PdfFormCodec
        val row = arrayOfNulls<Any?>(c.STRIDE)
        row[c.ID] = id
        row[c.TYPE] = type
        row[c.RECT] = rect
        row[c.NAME] = name.toByteArray(Charsets.UTF_8)
        row[c.VALUE] = value.toByteArray(Charsets.UTF_8)
        row[c.OPTIONS] = options
        row[c.EXPORTS] = exports
        row[c.SELECTED] = selected
        row[c.FLAGS] = flags
        row[c.MAX_LEN] = maxLength
        row[c.TOOLTIP] = tooltip.toByteArray(Charsets.UTF_8)
        row[c.SCRIPTS] = scripts
        row[c.CHECKED] = checked
        row[c.ON_STATE] = onState.toByteArray(Charsets.UTF_8)
        row[c.SIGNED] = signed
        row[c.HAS_APPEARANCE] = hasAppearance
        return row.map { it as Any? }.toTypedArray()
    }

    private fun decodeOne(row: Array<Any?>, page: Int = 0): PdfFormField = PdfFormCodec.decode(row, page).single()

    @Test
    fun `a text widget is decoded with its name, value, rectangle and page`() {
        val field = decodeOne(raw(value = "Ada", name = "Given"), page = 3)
        assertThat(field.id).isEqualTo(12)
        assertThat(field.page).isEqualTo(3)
        assertThat(field.name).isEqualTo("Given")
        assertThat(field.value).isEqualTo("Ada")
        assertThat(field.type).isEqualTo(FormFieldType.TEXT)
        assertThat(field.rect).isEqualTo(PdfRect(10f, 20f, 110f, 40f))
        assertThat(field.hasAppearance).isTrue()
    }

    @Test
    fun `every pdf widget type is read as its field type`() {
        val expected = mapOf(
            1 to FormFieldType.BUTTON,
            2 to FormFieldType.CHECKBOX,
            3 to FormFieldType.COMBO_BOX,
            4 to FormFieldType.LIST_BOX,
            5 to FormFieldType.RADIO,
            6 to FormFieldType.SIGNATURE,
            7 to FormFieldType.TEXT,
            0 to FormFieldType.BUTTON,
            99 to FormFieldType.BUTTON,
        )
        expected.forEach { (code, type) ->
            assertThat(PdfFormCodec.typeOf(code)).isEqualTo(type)
            assertThat(decodeOne(raw(type = code)).type).isEqualTo(type)
        }
    }

    @Test
    fun `a widget with a null id is skipped and the others are kept`() {
        val rows = arrayOf<Any?>(*raw(id = null), *raw(id = 30, name = "Kept"))
        val fields = PdfFormCodec.decode(rows, page = 0)
        assertThat(fields.map { it.name }).containsExactly("Kept")
    }

    @Test
    fun `two widgets are read in the order the page lists them`() {
        val rows = arrayOf<Any?>(*raw(id = 1, name = "A"), *raw(id = 2, name = "B"))
        assertThat(PdfFormCodec.decode(rows, page = 0).map { it.id }).containsExactly(1, 2).inOrder()
    }

    @Test
    fun `an empty or missing array decodes to no fields`() {
        assertThat(PdfFormCodec.decode(arrayOf(), page = 0)).isEmpty()
    }

    @Test
    fun `a check box carries its tick and on-state, and a blank on-state is none`() {
        val ticked = decodeOne(raw(type = 2, checked = true, onState = "Yes"))
        assertThat(ticked.type).isEqualTo(FormFieldType.CHECKBOX)
        assertThat(ticked.checked).isTrue()
        assertThat(ticked.onState).isEqualTo("Yes")
        assertThat(decodeOne(raw(type = 2, onState = "")).onState).isNull()
    }

    @Test
    fun `a combo box gives its labels, export values and selection`() {
        val field = decodeOne(
            raw(
                type = 3,
                options = arrayOf<Any?>("Red".toByteArray(), "Blue".toByteArray()),
                exports = arrayOf<Any?>("r".toByteArray(), ByteArray(0)),
                selected = arrayOf<Any?>("Blue".toByteArray()),
            ),
        )
        assertThat(field.type).isEqualTo(FormFieldType.COMBO_BOX)
        assertThat(field.options).containsExactly(
            FormFieldOption(label = "Red", exportValue = "r"),
            FormFieldOption(label = "Blue", exportValue = "Blue"),
        ).inOrder()
        assertThat(field.selected).containsExactly("Blue")
    }

    @Test
    fun `a list box with several selections keeps each one`() {
        val field = decodeOne(
            raw(
                type = 4,
                flags = PdfFormField.FLAG_MULTI_SELECT,
                options = arrayOf<Any?>("a".toByteArray(), "b".toByteArray(), "c".toByteArray()),
                selected = arrayOf<Any?>("a".toByteArray(), "c".toByteArray()),
            ),
        )
        assertThat(field.multiSelect).isTrue()
        assertThat(field.selected).containsExactly("a", "c").inOrder()
    }

    @Test
    fun `scripts are read in K, F, V, C order and an absent one is null`() {
        val scripts = arrayOf<ByteArray?>(
            "AFNumber_Keystroke(2, 0, 0, 0, \"\", true);".toByteArray(),
            null,
            null,
            "AFSimple_Calculate(\"SUM\", [\"a\"]);".toByteArray(),
        )
        val field = decodeOne(raw(scripts = scripts))
        assertThat(field.scripts).isEqualTo(
            FormFieldScripts(
                keystroke = "AFNumber_Keystroke(2, 0, 0, 0, \"\", true);",
                format = null,
                validate = null,
                calculate = "AFSimple_Calculate(\"SUM\", [\"a\"]);",
            ),
        )
    }

    @Test
    fun `a missing script array means no scripts`() {
        val row = raw()
        row[PdfFormCodec.SCRIPTS] = null
        assertThat(decodeOne(row).scripts).isEqualTo(FormFieldScripts.NONE)
    }

    @Test
    fun `flags, a maximum length and a tooltip are read`() {
        val field = decodeOne(
            raw(flags = PdfFormField.FLAG_COMB or PdfFormField.FLAG_REQUIRED, maxLength = 8, tooltip = "Postcode"),
        )
        assertThat(field.comb).isTrue()
        assertThat(field.required).isTrue()
        assertThat(field.maxLength).isEqualTo(8)
        assertThat(field.tooltip).isEqualTo("Postcode")
    }

    @Test
    fun `a signature field reports whether it is signed`() {
        val field = decodeOne(raw(type = 6, signed = false, hasAppearance = false))
        assertThat(field.type).isEqualTo(FormFieldType.SIGNATURE)
        assertThat(field.signed).isFalse()
        assertThat(field.hasAppearance).isFalse()
    }

    @Test
    fun `a short or missing rectangle is an empty box at the origin`() {
        assertThat(decodeOne(raw(rect = floatArrayOf(1f, 2f))).rect).isEqualTo(PdfRect(0f, 0f, 0f, 0f))
        assertThat(decodeOne(raw(rect = null)).rect).isEqualTo(PdfRect(0f, 0f, 0f, 0f))
    }

    @Test
    fun `text is decoded as UTF-8, including characters outside the BMP`() {
        val field = decodeOne(raw(value = "Zoë 😀 日本", name = "名前"))
        assertThat(field.value).isEqualTo("Zoë 😀 日本")
        assertThat(field.name).isEqualTo("名前")
    }

    @Test
    fun `a missing text is empty, not null`() {
        val row = raw()
        row[PdfFormCodec.VALUE] = null
        assertThat(decodeOne(row).value).isEmpty()
    }

    @Test
    fun `a field's read-only, multiline and password flags are read from its bits`() {
        val text = decodeOne(raw(flags = PdfFormField.FLAG_MULTILINE or PdfFormField.FLAG_PASSWORD or PdfFormField.FLAG_READ_ONLY))
        assertThat(text.multiline).isTrue()
        assertThat(text.password).isTrue()
        assertThat(text.readOnly).isTrue()
        val button = decodeOne(raw(type = 2, flags = PdfFormField.FLAG_MULTILINE))
        assertThat(button.multiline).isFalse()
    }

    @Test
    fun `the field a row describes is the one the form would give`() {
        val expected = PdfFormField(
            id = 12,
            page = 0,
            name = "Name",
            type = FormFieldType.TEXT,
            rect = PdfRect(10f, 20f, 110f, 40f),
            value = "",
            tooltip = "",
            hasAppearance = true,
        )
        assertThat(decodeOne(raw())).isEqualTo(expected)
    }
}
