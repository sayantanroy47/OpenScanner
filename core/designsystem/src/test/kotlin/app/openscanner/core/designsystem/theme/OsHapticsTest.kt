// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import android.content.Context
import android.view.View
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OsHapticsTest {
    /** A view that records the haptic effects it is asked to play. */
    private class RecordingView(context: Context) : View(context) {
        val played = mutableListOf<Int>()

        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            played += feedbackConstant
            return true
        }

        override fun performHapticFeedback(feedbackConstant: Int, flags: Int): Boolean {
            played += feedbackConstant
            return true
        }
    }

    @Test
    fun a_cue_plays_when_haptics_are_on() {
        val view = RecordingView(ApplicationProvider.getApplicationContext())

        OsHaptics(view, enabled = true).perform(HapticCue.ERROR)

        assertThat(view.played).isNotEmpty()
    }

    @Test
    fun no_cue_plays_when_the_person_has_switched_haptics_off() {
        val view = RecordingView(ApplicationProvider.getApplicationContext())

        HapticCue.entries.forEach { OsHaptics(view, enabled = false).perform(it) }

        assertThat(view.played).isEmpty()
    }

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
