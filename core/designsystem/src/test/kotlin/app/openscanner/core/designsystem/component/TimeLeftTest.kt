// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** How a job's estimate is rounded for people before "About 40 seconds left." is written. */
class TimeLeftTest {
    @Test
    fun `no estimate, or one already passed, says nothing`() {
        assertThat(timeLeftOf(0)).isNull()
        assertThat(timeLeftOf(-3)).isNull()
    }

    @Test
    fun `seconds round up to a multiple of five`() {
        assertThat(timeLeftOf(1)).isEqualTo(TimeLeft.Seconds(5))
        assertThat(timeLeftOf(5)).isEqualTo(TimeLeft.Seconds(5))
        assertThat(timeLeftOf(37)).isEqualTo(TimeLeft.Seconds(40))
        assertThat(timeLeftOf(55)).isEqualTo(TimeLeft.Seconds(55))
    }

    @Test
    fun `from 56 seconds the estimate is in whole minutes, rounded up`() {
        assertThat(timeLeftOf(56)).isEqualTo(TimeLeft.Minutes(1))
        assertThat(timeLeftOf(60)).isEqualTo(TimeLeft.Minutes(1))
        assertThat(timeLeftOf(61)).isEqualTo(TimeLeft.Minutes(2))
        assertThat(timeLeftOf(170)).isEqualTo(TimeLeft.Minutes(3))
    }
}
