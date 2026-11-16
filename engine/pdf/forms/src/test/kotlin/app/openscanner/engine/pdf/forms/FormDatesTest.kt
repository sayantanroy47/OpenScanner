// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormDatesTest {
    private fun field(keystroke: String? = null, format: String? = null): PdfFormField = PdfFormField(
        id = 1,
        page = 0,
        name = "Date",
        type = FormFieldType.TEXT,
        rect = PdfRect(0f, 0f, 100f, 12f),
        value = "",
        scripts = FormFieldScripts(keystroke = keystroke, format = format),
    )

    // --- which pattern a script names ---------------------------------------------------------

    @Test
    fun `the named pattern of an AFDate_KeystrokeEx call is the pattern`() {
        assertThat(AcrobatRunner.datePattern("AFDate_KeystrokeEx(\"mm/dd/yyyy\");")).isEqualTo("mm/dd/yyyy")
    }

    @Test
    fun `the named pattern of an AFDate_FormatEx call is the pattern`() {
        assertThat(AcrobatRunner.datePattern("AFDate_FormatEx(\"d mmm yyyy\");")).isEqualTo("d mmm yyyy")
    }

    @Test
    fun `an indexed AFDate call names the pattern at that index in Acrobat's order`() {
        assertThat(AcrobatRunner.datePattern("AFDate_Format(0);")).isEqualTo("m/d")
        assertThat(AcrobatRunner.datePattern("AFDate_Keystroke(2);")).isEqualTo("mm/dd/yy")
        assertThat(AcrobatRunner.datePattern("AFDate_Keystroke(7);")).isEqualTo("yy-mm-dd")
        assertThat(AcrobatRunner.datePattern("AFDate_Format(10);")).isEqualTo("mmm d, yyyy")
    }

    @Test
    fun `an index outside the list names no pattern`() {
        assertThat(AcrobatRunner.datePattern("AFDate_Format(99);")).isNull()
        assertThat(AcrobatRunner.datePattern("AFDate_Keystroke(40);")).isNull()
    }

    @Test
    fun `a script with no date call names no pattern`() {
        assertThat(AcrobatRunner.datePattern("AFNumber_Format(2, 0, 0, 0, \"\", true);")).isNull()
        assertThat(AcrobatRunner.datePattern("AFSimple_Calculate(\"SUM\", \"a\");")).isNull()
        assertThat(AcrobatRunner.datePattern("this is not a script (((")).isNull()
        assertThat(AcrobatRunner.datePattern("")).isNull()
    }

    @Test
    fun `an empty named pattern names none`() {
        assertThat(AcrobatRunner.datePattern("AFDate_KeystrokeEx(\"\");")).isNull()
    }

    // --- which field is a date field ----------------------------------------------------------

    @Test
    fun `a field is a date field when its keystroke or its format script names a pattern`() {
        assertThat(FormDates.patternOf(field(keystroke = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"))).isEqualTo("mm/dd/yyyy")
        assertThat(FormDates.patternOf(field(format = "AFDate_FormatEx(\"yyyy-mm-dd\");"))).isEqualTo("yyyy-mm-dd")
    }

    @Test
    fun `the keystroke pattern wins over the format pattern when both are named`() {
        val both = field(keystroke = "AFDate_KeystrokeEx(\"dd/mm/yyyy\");", format = "AFDate_FormatEx(\"mm/dd/yy\");")
        assertThat(FormDates.patternOf(both)).isEqualTo("dd/mm/yyyy")
    }

    @Test
    fun `a field with no date script is not a date field`() {
        assertThat(FormDates.patternOf(field())).isNull()
        assertThat(FormDates.patternOf(field(format = "AFNumber_Format(2, 0, 0, 0, \"\", true);"))).isNull()
    }

    // --- the text of a picked day -------------------------------------------------------------

    @Test
    fun `a picked day is written in the field's pattern`() {
        assertThat(FormDates.render(2026, 10, 18, "mm/dd/yyyy")).isEqualTo("10/18/2026")
        assertThat(FormDates.render(2026, 3, 4, "dd/mm/yy")).isEqualTo("04/03/26")
        assertThat(FormDates.render(2026, 10, 18, "d mmmm yyyy")).isEqualTo("18 October 2026")
        assertThat(FormDates.render(2026, 10, 18, "yy-mm-dd")).isEqualTo("26-10-18")
        assertThat(FormDates.render(2026, 10, 18, "m/d/yy h:MM tt")).isNull()
    }

    @Test
    fun `a picked day reads back as the same day in its pattern`() {
        val pattern = "mmm d, yyyy"
        val text = FormDates.render(1999, 12, 31, pattern)!!
        val back = AcrobatDateTime.parse(text, pattern)
        assertThat(back?.year).isEqualTo(1999)
        assertThat(back?.month).isEqualTo(12)
        assertThat(back?.day).isEqualTo(31)
    }

    @Test
    fun `a picked day is accepted by the field's own commit rule`() {
        val script = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"
        val text = FormDates.render(2028, 2, 29, "mm/dd/yyyy")!!
        assertThat(AcrobatRunner.commit(script, text)).isEqualTo(ScriptOutcome.Ran(true))
    }
}
