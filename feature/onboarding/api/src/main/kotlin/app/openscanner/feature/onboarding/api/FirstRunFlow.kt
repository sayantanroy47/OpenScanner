// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.api

/**
 * Where the first run is (Milestone R, R.12, the O2 call): the first scan is the first screen, so the steps are the camera's
 * own first-run frame, the wait for the system's camera prompt, the live camera and the Library.
 */
enum class FirstRunStep {
    /** The camera frame that asks for nothing yet: "Turn on the camera" and "Look around first". */
    INTRO,

    /** "Turn on the camera" was tapped and the system's prompt is on screen. */
    ASKING,

    /** The camera is live, in Document mode with the modes and the settings out of sight. */
    LIVE,

    /** The first run is over and the Library is what the person sees. */
    LIBRARY,
}

/** What happened on the first-run screen, from the person or from the system. */
sealed interface FirstRunEvent {
    /** The screen opened. [cameraGranted] is whether the camera is already allowed, so the intro is not needed. */
    data class Opened(val cameraGranted: Boolean) : FirstRunEvent

    /** "Turn on the camera" was tapped: the system's prompt is next. */
    data object TurnOn : FirstRunEvent

    /** The system's prompt was answered. A refusal, or a permanent one the prompt does not show, sends the person to the Library. */
    data class Answered(val granted: Boolean) : FirstRunEvent

    /** "Look around first" was tapped: the empty Library, which says how to turn the camera on. */
    data object LookAround : FirstRunEvent
}

/**
 * The first run's state machine, as pure rules so every path is tested without a screen or a camera.
 *
 * A camera already allowed skips the intro. A refused camera never strands the person: the answer leads to the Library,
 * whose empty state explains how to turn it on. Looking around always leads to the Library.
 */
object FirstRunFlow {
    /** The step that follows [event] from [step]. */
    fun next(step: FirstRunStep, event: FirstRunEvent): FirstRunStep = when (event) {
        is FirstRunEvent.Opened -> if (event.cameraGranted) FirstRunStep.LIVE else FirstRunStep.INTRO

        FirstRunEvent.TurnOn -> if (step == FirstRunStep.INTRO) FirstRunStep.ASKING else step

        is FirstRunEvent.Answered -> when {
            step != FirstRunStep.ASKING -> step
            event.granted -> FirstRunStep.LIVE
            else -> FirstRunStep.LIBRARY
        }

        FirstRunEvent.LookAround -> FirstRunStep.LIBRARY
    }

    /** True when the first run has ended and the person should be on the Library. */
    fun leavesFirstRun(step: FirstRunStep): Boolean = step == FirstRunStep.LIBRARY
}
