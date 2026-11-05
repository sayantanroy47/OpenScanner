// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Test

/** One way of writing a day and a time, in the phone's language (critique 2026-10-26). */
class OsDatesTest {
    private val moment = ZonedDateTime.of(2026, 10, 26, 16, 57, 0, 0, ZoneOffset.UTC)

    @Test
    fun `American English puts the month first and uses a 12-hour clock`() {
        assertThat(OsDates.dayMonth(moment, Locale.US)).isEqualTo("Oct 26")
        assertThat(OsDates.clock(moment, Locale.US).replace(' ', ' ')).isEqualTo("4:57 PM")
        assertThat(OsDates.dayMonthClock(moment, Locale.US).replace(' ', ' ')).isEqualTo("Oct 26, 4:57 PM")
    }

    @Test
    fun `British English puts the day first and uses a 24-hour clock`() {
        assertThat(OsDates.dayMonth(moment, Locale.UK)).isEqualTo("26 Oct")
        assertThat(OsDates.clock(moment, Locale.UK)).isEqualTo("16:57")
        assertThat(OsDates.dayMonthClock(moment, Locale.UK)).isEqualTo("26 Oct, 16:57")
    }

    @Test
    fun `a whole date keeps its year`() {
        assertThat(OsDates.date(LocalDate.of(2026, 10, 1), Locale.UK)).isEqualTo("1 Oct 2026")
    }

    @Test
    fun `a month on its own and a month with its year keep no day`() {
        val day = LocalDate.of(2026, 10, 26)
        assertThat(OsDates.month(day, Locale.UK)).isEqualTo("October")
        assertThat(OsDates.monthYear(day, Locale.UK)).isEqualTo("October 2026")
        assertThat(OsDates.monthYear(day, Locale.US)).isEqualTo("October 2026")
        assertThat(OsDates.monthYear(day, Locale.GERMANY)).isEqualTo("Oktober 2026")
    }

    @Test
    fun `a month has a short name for the chips`() {
        assertThat(OsDates.monthShort(LocalDate.of(2026, 10, 26), Locale.US)).isEqualTo("Oct")
    }

    @Test
    fun `a weekday is named in full or short`() {
        val monday = LocalDate.of(2026, 10, 26)
        assertThat(OsDates.weekday(monday, Locale.UK)).isEqualTo("Monday")
        assertThat(OsDates.weekday(monday, Locale.UK, short = true)).isEqualTo("Mon")
    }

    @Test
    fun `the month with its year never keeps a day, whatever the language`() {
        listOf(Locale.US, Locale.UK, Locale.GERMANY, Locale.FRANCE, Locale.JAPAN, Locale.KOREA, Locale("hi", "IN")).forEach { locale ->
            val text = OsDates.monthYearPattern(locale)
            assertThat(text).doesNotContain("d")
            assertThat(text).contains("M")
        }
    }

    @Test
    fun `the day and month never keep a year, whatever the language`() {
        listOf(Locale.US, Locale.UK, Locale.GERMANY, Locale.FRANCE, Locale.JAPAN, Locale.KOREA, Locale("hi", "IN")).forEach { locale ->
            assertThat(OsDates.dayMonthPattern(locale)).doesNotContain("y")
        }
    }
}
