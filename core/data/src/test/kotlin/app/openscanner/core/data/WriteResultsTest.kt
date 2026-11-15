// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import org.junit.Test
import java.io.IOException

/** A cancelled repository write is rethrown, and a failed one is a failure result, not a crash (R14b). */
class WriteResultsTest {
    @Test
    fun a_failed_write_is_a_failure_result() {
        val result = writeResult("error_test") { throw IOException("no space left on device") }

        assertThat(result.isSuccess).isFalse()
    }

    @Test
    fun a_successful_write_keeps_its_value() {
        val result = writeResult("error_test") { 7 }

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo(7)
    }

    @Test(expected = CancellationException::class)
    fun a_cancelled_write_is_rethrown_not_reported_as_a_failure() {
        writeResult("error_test") { throw CancellationException("cancelled") }
    }
}
