// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AcrobatDateTimeTest {
    // --- the index tables -------------------------------------------------------------------

    @Test
    fun `the date and time indexes follow Acrobat's list`() {
        assertThat(AcrobatDateTime.dateFormat(0)).isEqualTo("m/d")
        assertThat(AcrobatDateTime.dateFormat(2)).isEqualTo("mm/dd/yy")
        assertThat(AcrobatDateTime.dateFormat(12)).isEqualTo("m/d/yy h:MM tt")
        assertThat(AcrobatDateTime.dateFormat(14)).isNull()
        assertThat(AcrobatDateTime.dateFormat(-1)).isNull()
        assertThat(AcrobatDateTime.timeFormat(0)).isEqualTo("HH:MM")
        assertThat(AcrobatDateTime.timeFormat(1)).isEqualTo("h:MM tt")
        assertThat(AcrobatDateTime.timeFormat(3)).isEqualTo("h:MM:ss tt")
        assertThat(AcrobatDateTime.timeFormat(4)).isNull()
    }

    // --- formatDate -------------------------------------------------------------------------

    @Test
    fun `a date is written in the pattern`() {
        assertThat(AcrobatDateTime.formatDate("3/4/2026", "mm/dd/yyyy")).isEqualTo("03/04/2026")
        assertThat(AcrobatDateTime.formatDate("3/4/2026", "m/d/yyyy")).isEqualTo("3/4/2026")
        // A numeric date is not read in another day and month order: the typed text is left as it is (A12b-023).
        assertThat(AcrobatDateTime.formatDate("3/4/2026", "dd-mm-yy")).isEqualTo("3/4/2026")
    }

    @Test
    fun `a date typed in a common form is read and written in the pattern`() {
        assertThat(AcrobatDateTime.formatDate("2026-03-04", "mm/dd/yyyy")).isEqualTo("03/04/2026")
        assertThat(AcrobatDateTime.formatDate("March 4, 2026", "dd.mm.yyyy")).isEqualTo("04.03.2026")
    }

    @Test
    fun `month names are written in full or in three letters`() {
        assertThat(AcrobatDateTime.formatDate("March 4, 2026", "mmmm d, yyyy")).isEqualTo("March 4, 2026")
        assertThat(AcrobatDateTime.formatDate("March 4, 2026", "mmm d, yyyy")).isEqualTo("Mar 4, 2026")
        assertThat(AcrobatDateTime.formatDate("4 March 2026", "d-mmm-yy")).isEqualTo("4-Mar-26")
    }

    @Test
    fun `a date that is not a date is returned as it was`() {
        assertThat(AcrobatDateTime.formatDate("02/29/2023", "mm/dd/yyyy")).isEqualTo("02/29/2023")
        assertThat(AcrobatDateTime.formatDate("13/13/2026", "mm/dd/yyyy")).isEqualTo("13/13/2026")
        assertThat(AcrobatDateTime.formatDate("04/31/2026", "mm/dd/yyyy")).isEqualTo("04/31/2026")
        assertThat(AcrobatDateTime.formatDate("soon", "mm/dd/yyyy")).isEqualTo("soon")
        assertThat(AcrobatDateTime.formatDate("", "mm/dd/yyyy")).isEqualTo("")
    }

    @Test
    fun `a leap day is a date in a leap year only`() {
        assertThat(AcrobatDateTime.formatDate("02/29/2024", "mm/dd/yyyy")).isEqualTo("02/29/2024")
        assertThat(AcrobatDateTime.isComplete("02/29/2024", "mm/dd/yyyy")).isTrue()
        assertThat(AcrobatDateTime.isComplete("02/29/2100", "mm/dd/yyyy")).isFalse()
        assertThat(AcrobatDateTime.isComplete("02/29/2000", "mm/dd/yyyy")).isTrue()
    }

    @Test
    fun `two digit years below fifty are in the 2000s and the rest in the 1900s`() {
        assertThat(AcrobatDateTime.parse("1/2/05", "m/d/yy")!!.year).isEqualTo(2005)
        assertThat(AcrobatDateTime.parse("1/2/49", "m/d/yy")!!.year).isEqualTo(2049)
        assertThat(AcrobatDateTime.parse("1/2/50", "m/d/yy")!!.year).isEqualTo(1950)
        assertThat(AcrobatDateTime.parse("1/2/99", "m/d/yy")!!.year).isEqualTo(1999)
    }

    @Test
    fun `a date with no day is written from its month and year`() {
        assertThat(AcrobatDateTime.formatDate("03/26", "mm/yy")).isEqualTo("03/26")
        assertThat(AcrobatDateTime.formatDate("3/2026", "mm/yyyy")).isEqualTo("03/2026")
        assertThat(AcrobatDateTime.parse("03/26", "mm/yy")).isEqualTo(DateFields(year = 2026, month = 3))
    }

    // --- time -------------------------------------------------------------------------------

    @Test
    fun `a 12 hour time with a marker reads as its 24 hour value`() {
        assertThat(AcrobatDateTime.parse("2:30 PM", "h:MM tt")).isEqualTo(DateFields(hour = 14, minute = 30))
        assertThat(AcrobatDateTime.parse("12:00 AM", "h:MM tt")).isEqualTo(DateFields(hour = 0, minute = 0))
        assertThat(AcrobatDateTime.parse("12:15 PM", "h:MM tt")).isEqualTo(DateFields(hour = 12, minute = 15))
    }

    @Test
    fun `a 12 hour time is written with its marker`() {
        assertThat(AcrobatDateTime.formatTime("14:30", "h:MM tt")).isEqualTo("2:30 PM")
        assertThat(AcrobatDateTime.formatTime("00:05", "h:MM tt")).isEqualTo("12:05 AM")
        assertThat(AcrobatDateTime.formatTime("9:05", "HH:MM")).isEqualTo("09:05")
    }

    @Test
    fun `a time with seconds is written with them`() {
        assertThat(AcrobatDateTime.formatTime("14:30:05", "HH:MM:ss")).isEqualTo("14:30:05")
        assertThat(AcrobatDateTime.formatTime("14:30:00", "h:MM:ss tt")).isEqualTo("2:30:00 PM")
        assertThat(AcrobatDateTime.formatTime("14:30", "h:MM:ss tt")).isEqualTo("14:30")
    }

    @Test
    fun `a 12 hour value outside one to twelve, or without a marker, is refused`() {
        assertThat(AcrobatDateTime.parse("13:00 PM", "h:MM tt")).isNull()
        assertThat(AcrobatDateTime.parse("2:30", "h:MM")).isNull()
        assertThat(AcrobatDateTime.parse("25:00", "HH:MM")).isNull()
        assertThat(AcrobatDateTime.parse("10:60", "HH:MM")).isNull()
    }

    @Test
    fun `a date and time together are one value`() {
        assertThat(AcrobatDateTime.formatDate("3/4/26 2:30 PM", "m/d/yy h:MM tt")).isEqualTo("3/4/26 2:30 PM")
        assertThat(AcrobatDateTime.formatDate("3/4/26 14:30", "m/d/yy HH:MM")).isEqualTo("3/4/26 14:30")
    }

    @Test
    fun `a time pattern through formatTime falls back to the common times`() {
        assertThat(AcrobatDateTime.formatTime("2:30 pm", "HH:MM")).isEqualTo("14:30")
        assertThat(AcrobatDateTime.formatTime("14:30:59", "HH:MM")).isEqualTo("14:30")
    }

    // --- parse and render -------------------------------------------------------------------

    @Test
    fun `text that is longer or shorter than its pattern does not parse`() {
        assertThat(AcrobatDateTime.parse("3/4/2026 ", "mm/dd/yyyy")).isNull()
        assertThat(AcrobatDateTime.parse("3/4", "mm/dd/yyyy")).isNull()
        assertThat(AcrobatDateTime.parse("3/4/2026", "mm/dd/yyyy")).isNotNull()
    }

    @Test
    fun `the month name matches regardless of its case`() {
        assertThat(AcrobatDateTime.parse("march 4, 2026", "mmmm d, yyyy")?.month).isEqualTo(3)
        assertThat(AcrobatDateTime.parse("MAR 4, 2026", "mmm d, yyyy")?.month).isEqualTo(3)
    }

    @Test
    fun `render names the fields the value has and refuses one it lacks`() {
        assertThat(AcrobatDateTime.render(DateFields(year = 2026, month = 3, day = 4), "d-mmm-yy")).isEqualTo("4-Mar-26")
        assertThat(AcrobatDateTime.render(DateFields(year = 2026), "mm/dd/yyyy")).isNull()
        assertThat(AcrobatDateTime.render(DateFields(hour = 9, minute = 5, second = 3), "h:MM:ss tt")).isEqualTo("9:05:03 AM")
    }

    @Test
    fun `render writes a literal the pattern holds as it is`() {
        assertThat(AcrobatDateTime.render(DateFields(year = 2026, month = 1, day = 2), "yyyy/mm/dd (Sat)")).isEqualTo("2026/01/02 (Sat)")
    }

    // --- keystroke --------------------------------------------------------------------------

    @Test
    fun `a date is typed with its digits, separators and letters`() {
        assertThat(AcrobatDateTime.acceptsKeystroke("03/04/2026", "mm/dd/yyyy")).isTrue()
        assertThat(AcrobatDateTime.acceptsKeystroke("03-04", "mm/dd/yyyy")).isTrue()
        assertThat(AcrobatDateTime.acceptsKeystroke("Mar", "mmm d, yyyy")).isTrue()
        assertThat(AcrobatDateTime.acceptsKeystroke("", "mm/dd/yyyy")).isTrue()
    }

    @Test
    fun `a symbol that no date uses is refused, and so is a value too long to be a date`() {
        assertThat(AcrobatDateTime.acceptsKeystroke("03\$04", "mm/dd/yyyy")).isFalse()
        assertThat(AcrobatDateTime.acceptsKeystroke("x".repeat(41), "mm/dd/yyyy")).isFalse()
    }

    @Test
    fun `a committed value must be a whole date`() {
        assertThat(AcrobatDateTime.isComplete("3/4/2026", "mm/dd/yyyy")).isTrue()
        assertThat(AcrobatDateTime.isComplete("3/4", "mm/dd/yyyy")).isFalse()
        assertThat(AcrobatDateTime.isComplete("3/4/2026", "m/d/yy")).isFalse()
    }

    // --- every pattern round trips ------------------------------------------------------

    @Test
    fun `every date pattern renders the date it parses`() {
        val fields = DateFields(year = 2026, month = 3, day = 4, hour = 14, minute = 30)
        AcrobatDateTime.DATE_FORMATS.forEach { pattern ->
            val written = AcrobatDateTime.render(fields, pattern)
            assertThat(written).isNotNull()
            val parsed = AcrobatDateTime.parse(written!!, pattern)
            assertThat(parsed).isNotNull()
            assertThat(parsed!!.month).isEqualTo(3)
        }
    }

    @Test
    fun `every time pattern round trips the time`() {
        val fields = DateFields(hour = 14, minute = 30, second = 7)
        AcrobatDateTime.TIME_FORMATS.forEach { pattern ->
            val written = AcrobatDateTime.render(fields, pattern)!!
            val parsed = AcrobatDateTime.parse(written, pattern)!!
            assertThat(parsed.hour).isEqualTo(14)
            assertThat(parsed.minute).isEqualTo(30)
        }
    }
}
