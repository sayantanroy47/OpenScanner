// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.GregorianCalendar

class FillDatesTest {
    /** Noon on 18 October 2026, local time, so the day reads the same whatever the zone. */
    private val october18 = GregorianCalendar(2026, 9, 18, 12, 0).timeInMillis

    private fun dateField(value: String, keystroke: String? = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");") = PdfFormField(
        id = 1,
        page = 0,
        name = "Dob",
        type = FormFieldType.TEXT,
        rect = PdfRect(0f, 0f, 100f, 12f),
        value = value,
        scripts = FormFieldScripts(keystroke = keystroke),
    )

    private fun pending(text: String, tool: FillTool = FillTool.DATE) = PendingTextMark(
        page = 0,
        rect = PdfRect(0f, 0f, 50f, 12f),
        tool = tool,
        combCount = 6,
        text = text,
    )

    // ---- flat marks ------------------------------------------------------------------------------------------------

    @Test
    fun `a flat date mark reads as day, short month and year`() {
        assertThat(FillDates.flatText(2026, 10, 18)).isEqualTo("18 Oct 2026")
        assertThat(FillDates.flatText(2027, 1, 5)).isEqualTo("5 Jan 2027")
        assertThat(FillDates.flatText(2028, 12, 31)).isEqualTo("31 Dec 2028")
    }

    @Test
    fun `the day of a local time is its year, month and day`() {
        assertThat(FillDates.dayOf(october18)).isEqualTo(Triple(2026, 10, 18))
    }

    // ---- the picker's day ------------------------------------------------------------------------------------------

    @Test
    fun `a day the picker keeps is the same day when it is read back`() {
        listOf(Triple(2026, 10, 18), Triple(1999, 12, 31), Triple(2028, 2, 29), Triple(1970, 1, 1)).forEach { day ->
            val millis = FillDates.pickerMillis(day.first, day.second, day.third)
            assertThat(FillDates.pickerDay(millis)).isEqualTo(day)
        }
    }

    @Test
    fun `the picker keeps a day at UTC midnight`() {
        assertThat(FillDates.pickerMillis(1970, 1, 2)).isEqualTo(86_400_000L)
    }

    // ---- the day the picker opens on -------------------------------------------------------------------------------

    @Test
    fun `the picker opens on today when nothing date-like is waiting or focused`() {
        assertThat(FillDates.initialFor(FillSignUi(active = true), october18)).isEqualTo(Triple(2026, 10, 18))
    }

    @Test
    fun `the picker opens on the day a pending date mark already shows`() {
        val ui = FillSignUi(active = true, pendingText = pending("5 Jan 2027"))
        assertThat(FillDates.initialFor(ui, october18)).isEqualTo(Triple(2027, 1, 5))
    }

    @Test
    fun `a pending mark that is not a date mark does not give the picker its day`() {
        val ui = FillSignUi(active = true, pendingText = pending("5 Jan 2027", tool = FillTool.TEXT))
        assertThat(FillDates.initialFor(ui, october18)).isEqualTo(Triple(2026, 10, 18))
    }

    @Test
    fun `the picker opens on the day a focused date field already holds in its pattern`() {
        val ui = FillSignUi(active = true, fields = listOf(dateField("03/12/1990")), focusedId = 1)
        assertThat(FillDates.initialFor(ui, october18)).isEqualTo(Triple(1990, 3, 12))
    }

    @Test
    fun `a focused date field whose value is not a date opens on today`() {
        val ui = FillSignUi(active = true, fields = listOf(dateField("soon")), focusedId = 1)
        assertThat(FillDates.initialFor(ui, october18)).isEqualTo(Triple(2026, 10, 18))
    }

    @Test
    fun `a focused field that is not a date field opens on today`() {
        val ui = FillSignUi(
            active = true,
            fields = listOf(dateField("03/12/1990", keystroke = null)),
            focusedId = 1,
        )
        assertThat(FillDates.initialFor(ui, october18)).isEqualTo(Triple(2026, 10, 18))
    }
}
