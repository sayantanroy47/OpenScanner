// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The number on the undo ring: whole seconds left, rounded up, never negative (the ring shows what is left, not what has passed). */
class UndoCountdownSecondsTest {
    @Test
    fun `a full undo window reads as its whole seconds`() {
        assertThat(secondsLeftOf(8_000L)).isEqualTo(8)
    }

    @Test
    fun `part of a second still reads as a second`() {
        assertThat(secondsLeftOf(1L)).isEqualTo(1)
        assertThat(secondsLeftOf(7_001L)).isEqualTo(8)
    }

    @Test
    fun `a whole second is not rounded past itself`() {
        assertThat(secondsLeftOf(7_000L)).isEqualTo(7)
    }

    @Test
    fun `an expired window reads zero and never less`() {
        assertThat(secondsLeftOf(0L)).isEqualTo(0)
        assertThat(secondsLeftOf(-250L)).isEqualTo(0)
    }
}
