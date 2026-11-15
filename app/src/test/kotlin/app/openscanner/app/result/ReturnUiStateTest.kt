// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The return sheet's state rules: what the person may do while a scan is being handed to the caller (R15b-002). */
class ReturnUiStateTest {
    @Test
    fun cancelIsOffWhileTheScanIsBeingSent() {
        assertThat(ReturnUiState(sending = true).canCancel).isFalse()
        assertThat(ReturnUiState(sending = false).canCancel).isTrue()
    }

    @Test
    fun cancelStaysOnWhileTheSizeIsStillBeingMeasured() {
        // Measuring is not a hand-over: the person can still leave before anything is sent.
        assertThat(ReturnUiState(estimating = true, sending = false).canCancel).isTrue()
    }
}
