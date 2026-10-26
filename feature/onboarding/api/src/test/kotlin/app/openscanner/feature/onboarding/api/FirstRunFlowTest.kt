// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Every path of the first run: granted, refused, looked around, and an allowed camera that skips the intro (R.12). */
class FirstRunFlowTest {
    @Test
    fun `a camera not yet allowed opens on the intro that asks for nothing`() {
        val step = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.Opened(cameraGranted = false))

        assertThat(step).isEqualTo(FirstRunStep.INTRO)
    }

    @Test
    fun `a camera already allowed skips the intro and goes live`() {
        val step = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.Opened(cameraGranted = true))

        assertThat(step).isEqualTo(FirstRunStep.LIVE)
    }

    @Test
    fun `turning the camera on asks, and an allowed answer makes the first scan live`() {
        val asking = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.TurnOn)
        val live = FirstRunFlow.next(asking, FirstRunEvent.Answered(granted = true))

        assertThat(asking).isEqualTo(FirstRunStep.ASKING)
        assertThat(live).isEqualTo(FirstRunStep.LIVE)
    }

    @Test
    fun `a refused camera leads to the Library and never strands the person`() {
        val asking = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.TurnOn)
        val library = FirstRunFlow.next(asking, FirstRunEvent.Answered(granted = false))

        assertThat(library).isEqualTo(FirstRunStep.LIBRARY)
        assertThat(FirstRunFlow.leavesFirstRun(library)).isTrue()
    }

    @Test
    fun `looking around first opens the Library from the intro`() {
        val library = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.LookAround)

        assertThat(library).isEqualTo(FirstRunStep.LIBRARY)
    }

    @Test
    fun `looking around from the live camera also leaves for the Library`() {
        val library = FirstRunFlow.next(FirstRunStep.LIVE, FirstRunEvent.LookAround)

        assertThat(library).isEqualTo(FirstRunStep.LIBRARY)
    }

    @Test
    fun `an answer that was not asked for changes nothing`() {
        val intro = FirstRunFlow.next(FirstRunStep.INTRO, FirstRunEvent.Answered(granted = true))
        val live = FirstRunFlow.next(FirstRunStep.LIVE, FirstRunEvent.Answered(granted = false))

        assertThat(intro).isEqualTo(FirstRunStep.INTRO)
        assertThat(live).isEqualTo(FirstRunStep.LIVE)
    }

    @Test
    fun `the live camera and the intro do not end the first run`() {
        assertThat(FirstRunFlow.leavesFirstRun(FirstRunStep.INTRO)).isFalse()
        assertThat(FirstRunFlow.leavesFirstRun(FirstRunStep.ASKING)).isFalse()
        assertThat(FirstRunFlow.leavesFirstRun(FirstRunStep.LIVE)).isFalse()
    }
}
