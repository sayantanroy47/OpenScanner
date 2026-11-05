// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.common.OsDates
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** A run's time in the automations list and the log: the date and the clock, both in the phone's language, with the year kept. */
class AutomationTimeTest {
    @Test
    fun `a run time is the date then the clock, the same way the rest of the app writes a time`() {
        val time = ZonedDateTime.of(2026, 10, 26, 16, 57, 0, 0, ZoneId.systemDefault())
        val text = formatTime(time.toInstant().toEpochMilli())

        assertThat(text).isEqualTo("${OsDates.date(LocalDate.of(2026, 10, 26))}, ${OsDates.clock(time)}")
        assertThat(text).contains("2026")
    }
}
