// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The skeleton's timing (the states kit, P1): not before 300 ms, then at least 400 ms. The gate takes the time as a
 * number, so a test clock is just the numbers passed in.
 */
class DelayedLoadingGateTest {
    private val gate = DelayedLoadingGate(showAfterMillis = 300, holdMillis = 400)

    @Test
    fun `a load that ends before 300 ms never shows the skeleton`() {
        assertThat(gate.update(loading = true, nowMillis = 0)).isEqualTo(LoadingFrame(false, 300))
        assertThat(gate.update(loading = true, nowMillis = 120)).isEqualTo(LoadingFrame(false, 180))
        assertThat(gate.update(loading = false, nowMillis = 250)).isEqualTo(LoadingFrame(false, null))
    }

    @Test
    fun `a slow load shows the skeleton at 300 ms`() {
        gate.update(loading = true, nowMillis = 1_000)
        assertThat(gate.update(loading = true, nowMillis = 1_300)).isEqualTo(LoadingFrame(true, null))
        assertThat(gate.update(loading = true, nowMillis = 2_000)).isEqualTo(LoadingFrame(true, null))
    }

    @Test
    fun `a load that ends just after the skeleton showed holds it for 400 ms`() {
        gate.update(loading = true, nowMillis = 0)
        gate.update(loading = true, nowMillis = 300)
        // Done 50 ms after the skeleton appeared: it stays for the other 350 ms.
        assertThat(gate.update(loading = false, nowMillis = 350)).isEqualTo(LoadingFrame(true, 350))
        assertThat(gate.update(loading = false, nowMillis = 699)).isEqualTo(LoadingFrame(true, 1))
        assertThat(gate.update(loading = false, nowMillis = 700)).isEqualTo(LoadingFrame(false, null))
    }

    @Test
    fun `a load that ran long past the hold hides at once`() {
        gate.update(loading = true, nowMillis = 0)
        gate.update(loading = true, nowMillis = 300)
        assertThat(gate.update(loading = false, nowMillis = 5_000)).isEqualTo(LoadingFrame(false, null))
    }

    @Test
    fun `loading again during the hold keeps the skeleton without a new wait`() {
        gate.update(loading = true, nowMillis = 0)
        gate.update(loading = true, nowMillis = 300)
        gate.update(loading = false, nowMillis = 400)
        assertThat(gate.update(loading = true, nowMillis = 450)).isEqualTo(LoadingFrame(true, null))
    }

    @Test
    fun `a second load after the first finished waits its own 300 ms`() {
        gate.update(loading = true, nowMillis = 0)
        gate.update(loading = false, nowMillis = 100)
        assertThat(gate.update(loading = true, nowMillis = 1_000)).isEqualTo(LoadingFrame(false, 300))
        assertThat(gate.update(loading = true, nowMillis = 1_300)).isEqualTo(LoadingFrame(true, null))
    }

    @Test
    fun `not loading from the start shows nothing and asks for nothing`() {
        assertThat(gate.update(loading = false, nowMillis = 0)).isEqualTo(LoadingFrame(false, null))
    }

    @Test
    fun `the defaults are the board's 300 and 400 ms`() {
        val defaults = DelayedLoadingGate()
        assertThat(defaults.showAfterMillis).isEqualTo(300L)
        assertThat(defaults.holdMillis).isEqualTo(400L)
    }
}
