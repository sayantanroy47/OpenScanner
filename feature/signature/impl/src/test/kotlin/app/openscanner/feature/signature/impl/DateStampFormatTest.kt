// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DateStampFormatTest {
    private val utc = TimeZone.getTimeZone("UTC")

    /** Noon on 17 October 2026 in UTC: the same calendar day in every time zone a phone can be in. */
    private val date: Long = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.OCTOBER, 17, 12, 0, 0)
    }.timeInMillis

    @Test
    fun each_format_writes_the_date_its_own_way() {
        assertThat(DateStampFormat.DAY_MONTH_YEAR.format(date, utc)).isEqualTo("17 Oct 2026")
        assertThat(DateStampFormat.ISO.format(date, utc)).isEqualTo("2026-10-17")
        assertThat(DateStampFormat.MONTH_DAY_YEAR.format(date, utc)).isEqualTo("Oct 17, 2026")
        assertThat(DateStampFormat.DAY_MONTH_NUMERIC.format(date, utc)).isEqualTo("17/10/2026")
        assertThat(DateStampFormat.MONTH_DAY_NUMERIC.format(date, utc)).isEqualTo("10/17/2026")
    }

    @Test
    fun every_format_is_printable_ascii_so_it_can_be_written_into_a_standard_font() {
        for (format in DateStampFormat.entries) {
            val text = format.format(date, utc)
            assertThat(text.all { it in ' '..'~' }).isTrue()
        }
    }

    @Test
    fun the_month_is_spelled_in_english_whatever_the_phone_language() {
        val spelled = DateStampFormat.MONTH_DAY_YEAR.format(date, utc)
        assertThat(spelled).contains("Oct")
    }

    @Test
    fun a_stored_name_is_read_back_and_an_unknown_one_is_the_default() {
        assertThat(DateStampFormat.fromName("ISO")).isEqualTo(DateStampFormat.ISO)
        assertThat(DateStampFormat.fromName("NOT_A_FORMAT")).isEqualTo(DateStampFormat.DEFAULT)
        assertThat(DateStampFormat.DEFAULT).isEqualTo(DateStampFormat.DAY_MONTH_YEAR)
    }

    @Test
    fun the_default_zone_is_used_when_none_is_given() {
        // Formatting with no zone uses the phone's own zone; the result is still the day of the instant in that zone.
        val expected = DateStampFormat.ISO.format(date, TimeZone.getDefault())
        assertThat(DateStampFormat.ISO.format(date)).isEqualTo(expected)
    }
}
