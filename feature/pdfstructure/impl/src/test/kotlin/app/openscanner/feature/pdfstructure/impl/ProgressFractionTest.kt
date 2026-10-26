// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProgressFractionTest {
    @Test
    fun `a read of no pages is at zero, never a division by zero`() {
        assertThat(progressFraction(done = 0, total = 0)).isEqualTo(0f)
    }

    @Test
    fun `three of twelve pages read is a quarter`() {
        assertThat(progressFraction(done = 3, total = 12)).isWithin(1e-6f).of(0.25f)
    }

    @Test
    fun `a finished read is full, and a count past the total is clamped`() {
        assertThat(progressFraction(done = 12, total = 12)).isEqualTo(1f)
        assertThat(progressFraction(done = 13, total = 12)).isEqualTo(1f)
    }
}
