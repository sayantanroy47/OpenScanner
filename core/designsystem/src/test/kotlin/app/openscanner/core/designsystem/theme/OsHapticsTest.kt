// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.core.view.HapticFeedbackConstantsCompat
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OsHapticsTest {
    @Test
    fun success_and_failure_feel_different() {
        assertThat(OsHaptics.constantFor(HapticCue.SUCCESS)).isNotEqualTo(OsHaptics.constantFor(HapticCue.ERROR))
    }

    @Test
    fun the_capture_is_a_confirm_and_a_failure_is_a_reject() {
        assertThat(OsHaptics.constantFor(HapticCue.CAPTURE)).isEqualTo(HapticFeedbackConstantsCompat.CONFIRM)
        assertThat(OsHaptics.constantFor(HapticCue.ERROR)).isEqualTo(HapticFeedbackConstantsCompat.REJECT)
    }

    @Test
    fun every_cue_has_an_effect() {
        HapticCue.entries.forEach { cue -> assertThat(OsHaptics.constantFor(cue)).isAtLeast(0) }
    }
}
