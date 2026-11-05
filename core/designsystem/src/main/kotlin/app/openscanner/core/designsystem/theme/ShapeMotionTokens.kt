// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shape tokens. The design board's radius scale (it is not in the PRD, which only fixes the ≥ 48 dp
 * target and AA contrast): cards 24, panels 28, page 3, dock and orb 37/38.
 */
data class ShapeTokens(
    val card: Dp = 24.dp,
    val panel: Dp = 28.dp,
    val sheet: Dp = 28.dp,
    val chip: Dp = 16.dp,
    val row: Dp = 20.dp,
    val dock: Dp = 37.dp,
    val orb: Dp = 38.dp,
    /** Scanned pages keep the geometry of paper. */
    val page: Dp = 3.dp,
    val thumbnail: Dp = 6.dp,
    val indicator: Dp = 2.dp,
)

/**
 * Motion tokens (FR-UX-002, FR-UX-001, M1 tasks 1.2-04 and 1.2-05).
 *
 * Springs are named per *interaction class*, not per screen, so a theme can retune the whole app's feel.
 *
 * ## [animationsEnabled] is the flag reduce motion actually reads
 *
 * It replaces the proxy this file used to expose — `decorativeMotionEnabled()` computed
 * `motion.scrimMillis > 0`, which is true today and would silently become *false* for any theme that set a
 * zero scrim duration for an unrelated reason. A boolean that says what it means cannot be broken by a
 * duration being retuned, and it is the one thing a motion piece must consult.
 *
 * **It is a flag rather than "all durations are zero" because a duration and a spring are different
 * questions.** A spring animating to its target still *moves* even at `StiffnessHigh`; a piece that reads
 * only durations would keep animating. So a piece checks [animationsEnabled] and, when false, renders its
 * **end state directly** — not its start state, and not a fast animation to the end. That distinction is the
 * whole of 1.2-05: `reduceMotionRestFramesEqualRestingScreens` fails if a piece animates over 40 ms instead
 * of not animating at all.
 */
data class MotionTokens(
    /** The dock and orb responding to a tap. */
    val press: SpringSpec<Float> = spring(dampingRatio = 0.62f, stiffness = 900f),
    /** Panels, sheets and the mode switcher settling into place. */
    val settle: SpringSpec<Float> = spring(dampingRatio = 0.86f, stiffness = 420f),
    /** The orb's shape morph and the page stack fanning out. */
    val expressive: SpringSpec<Float> = spring(dampingRatio = 0.66f, stiffness = 260f),
    /** List reordering and page drops. */
    val drop: SpringSpec<Float> = spring(dampingRatio = 0.78f, stiffness = 620f),
    /** Durations for the few non-spring animations (scrims, chips). */
    val scrimMillis: Int = 180,
    val chipMillis: Int = 140,
    val snackbarMillis: Int = 220,
    /** The dock's labels fading and its fade into the camera or a sheet (A13-015). */
    val dockFadeMillis: Int = 260,
    /** The orb's fan folding back in when the press ends (A13-015). */
    val orbCloseMillis: Int = 180,
    /**
     * False when the person asked for reduced motion: the app's own switch, or the system's "Remove animations". Battery saver
     * lowers the glass tier and leaves motion alone.
     *
     * Every motion piece reads this; nothing reads a duration to decide whether to move. See this class's
     * KDoc.
     */
    val animationsEnabled: Boolean = true,
    /**
     * How long a staggered entry waits between consecutive items.
     *
     * Zero under reduce motion, which makes `riseIn(index)` collapse to "immediately at rest" with no
     * branch at the call site.
     */
    val staggerMillis: Int = 45,
) {
    /**
     * A motion-free variant, used when the user or the system asks for reduced motion (FR-UX-001).
     *
     * The springs are set to a **no-bounce, high-stiffness** spec rather than left alone, and the durations
     * to zero. Neither is what makes the pieces stop — [animationsEnabled] is — but a piece that reads a
     * duration directly (a scrim's fade, say) would otherwise still fade, so the token itself has to be
     * inert as well as flagged.
     */
    fun reduced(): MotionTokens = MotionTokens(
        press = SpringSpec(stiffness = Spring.StiffnessHigh, dampingRatio = Spring.DampingRatioNoBouncy),
        settle = SpringSpec(stiffness = Spring.StiffnessHigh, dampingRatio = Spring.DampingRatioNoBouncy),
        expressive = SpringSpec(stiffness = Spring.StiffnessHigh, dampingRatio = Spring.DampingRatioNoBouncy),
        drop = SpringSpec(stiffness = Spring.StiffnessHigh, dampingRatio = Spring.DampingRatioNoBouncy),
        scrimMillis = 0,
        chipMillis = 0,
        snackbarMillis = 0,
        dockFadeMillis = 0,
        orbCloseMillis = 0,
        animationsEnabled = false,
        staggerMillis = 0,
    )

    companion object {
        /**
         * Whether the person has asked for reduced motion: the app's own switch, or the system's "Remove animations", which is an
         * animator duration scale of zero. The system's answer counts because it is the setting people reach for; the app's switch
         * alone ignored it.
         */
        fun reduceMotionRequested(appSetting: Boolean, systemAnimatorScale: Float): Boolean =
            appSetting || systemAnimatorScale == 0f
    }
}

/**
 * The haptic spec (FR-UX-002). Named by interaction class so screens do not pick raw
 * `HapticFeedbackType`s.
 */
enum class HapticCue {
    /** The shutter fired. */
    CAPTURE,

    /** A crop handle snapped to a detected edge. */
    SNAP,

    /** A page landed in a new position. */
    DROP,

    /** Saving, export or OCR finished. */
    SUCCESS,

    /** An export, a save or a download failed. */
    ERROR,
}
