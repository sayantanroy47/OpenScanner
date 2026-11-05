// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

/**
 * Which frame single-page auto-capture takes (G-007). The page has to stay ready for the whole window (A1-011: about 1.5 s,
 * with the guidance engine's sharpness gate inside "ready"); the shot is then taken at a frame as sharp as the sharpest of the
 * window's last [lookbackMillis], not at whichever frame happened to end the window. A frame that is not that sharp waits for
 * one that is, for at most [graceMillis] after the window: a hand that settles a moment late still gets its shot.
 *
 * The focus measure is the guidance engine's unclamped variance of the Laplacian, the one continuous mode ranks frames by
 * (Dynamsoft's frame verification takes "the clearest of several verified frames" the same way). With an even focus the
 * first frame after the window is taken, exactly as before. Touched only on the analysis lane.
 */
internal class DwellPeak(
    private val lookbackMillis: Long = LOOKBACK_MILLIS,
    private val graceMillis: Long = GRACE_MILLIS,
) {
    private var peak = 0f

    /** Forgets the window's frames: the page stopped being ready, or a shot was taken. */
    fun reset() {
        peak = 0f
    }

    /**
     * One ready frame, [sinceReadyMillis] after the page became ready (negative when it is not ready), with the auto-capture
     * window [windowMillis] and the frame's [focus]. True when this frame is the one to take.
     */
    fun onFrame(sinceReadyMillis: Long, windowMillis: Long, focus: Float): Boolean {
        if (sinceReadyMillis < 0) {
            reset()
            return false
        }
        // Only the end of the window counts: a frame that was sharp a second ago says nothing about the page now.
        if (sinceReadyMillis >= windowMillis - lookbackMillis && focus > peak) peak = focus
        if (sinceReadyMillis < windowMillis) return false
        return focus >= peak * PEAK_SHARE || sinceReadyMillis >= windowMillis + graceMillis
    }

    companion object {
        /** The part of the window whose sharpest frame sets the bar: the last half second, five to eight frames. */
        const val LOOKBACK_MILLIS = 500L

        /** The longest the shot waits past the window for a frame that sharp. */
        const val GRACE_MILLIS = 300L

        /** How close to the window's sharpest a frame must be: the measure moves a few percent between frames of a still page. */
        const val PEAK_SHARE = 0.9f
    }
}
