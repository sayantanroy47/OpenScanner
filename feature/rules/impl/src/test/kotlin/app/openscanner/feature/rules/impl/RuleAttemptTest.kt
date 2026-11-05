// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A store, engine or library call a rules screen starts: a failure is reported as one, and a cancelled screen is not a failure. */
class RuleAttemptTest {
    @Test
    fun `a call that works gives its value`() = runTest {
        assertThat(attempt { 42 }.getOrNull()).isEqualTo(42)
    }

    @Test
    fun `a call that throws is a failure the screen can report`() = runTest {
        val result = attempt<Int> { throw IllegalStateException("store closed") }

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `a cancelled screen is rethrown, not reported as a failure`() = runTest {
        var rethrown: CancellationException? = null

        try {
            attempt<Unit> { throw CancellationException("screen gone") }
        } catch (cancelled: CancellationException) {
            rethrown = cancelled
        }

        assertThat(rethrown).isNotNull()
    }
}
