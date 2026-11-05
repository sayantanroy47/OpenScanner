// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A settings change that cannot be written is reported once; a cancelled screen is not a failure. */
class AutomationSettingsGuardTest {
    @Test
    fun `a change that works reports nothing`() = runTest {
        var failures = 0
        var written = false

        guarded(onFailure = { failures++ }) { written = true }

        assertThat(written).isTrue()
        assertThat(failures).isEqualTo(0)
    }

    @Test
    fun `a change that throws is reported once and does not end the app`() = runTest {
        var failures = 0

        guarded(onFailure = { failures++ }) { throw IllegalStateException("disk full") }

        assertThat(failures).isEqualTo(1)
    }

    @Test
    fun `a cancelled screen is rethrown and not reported as a failure`() = runTest {
        var failures = 0
        var rethrown: CancellationException? = null

        try {
            guarded(onFailure = { failures++ }) { throw CancellationException("screen gone") }
        } catch (cancelled: CancellationException) {
            rethrown = cancelled
        }

        assertThat(rethrown).isNotNull()
        assertThat(failures).isEqualTo(0)
    }
}
