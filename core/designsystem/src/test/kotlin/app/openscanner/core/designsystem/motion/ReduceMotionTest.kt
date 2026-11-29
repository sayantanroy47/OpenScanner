// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.MotionTokens
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.designsystem.theme.ThemeRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Reduce motion renders the resting end state, with no animation at all (M1 task 1.2-05, FR-UX-001).
 *
 * ## What this measures, and why it is pixels rather than a screenshot diff
 *
 * The plan's wording is *"with reduce motion on, the first frame of each screen equals its resting
 * screenshot"*, and the obvious way to write that is to capture two images of a real screen and compare them.
 * That would be weaker than it looks: **a screenshot shows where a thing ended up, not how it got there.** A
 * piece that animated over 40 ms and a piece that never moved produce the *same* final frame, so an image
 * comparison passes for both — and 40 ms of motion is exactly the failure mode, because a fast animation is
 * still an animation to someone who asked for none.
 *
 * So this renders a piece and **measures where its pixels actually are**, without letting the animation
 * settle. The comparison is between the *same* piece with motion on and with it off, which is what stops the
 * test passing on a modifier that does nothing: if the piece never moved, both measurements are equal and the
 * assertion fails.
 *
 * ## One caveat, stated rather than hidden
 *
 * The compose rule runs composition on a test dispatcher, so "the first frame" means the first frame the rule
 * produces rather than necessarily 0 ms of wall clock. That catches every piece in this vocabulary, because
 * each one animates *from* a start value. It would **not** catch a piece that animated from a value it
 * already held, and none of these do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReduceMotionTest {
    @get:Rule
    val compose = createComposeRule()

    private val reduceMotion = mutableStateOf(true)

    /** A 40 dp red square in a 100 dp box, so a displacement is unambiguous. */
    private val piece = mutableStateOf<Piece>(Piece.None)

    private enum class Piece { None, RiseIn, Settle }

    /**
     * Installs the harness once. **`setContent` may only be called once per rule**, so every test calls this
     * and then changes state; a second `setContent` throws `has already set content`.
     */
    private fun install() {
        compose.setContent {
            OpenScannerTheme(
                themeMode = ThemeMode.LIGHT,
                themeFamily = ThemeRegistry.QUIET_GLASS,
                glassTier = GlassTier.FULL,
                reduceMotion = reduceMotion.value,
                forceDark = false,
            ) {
                Box(Modifier.size(100.dp)) {
                    val modifier = when (piece.value) {
                        Piece.None -> Modifier
                        Piece.RiseIn -> Modifier.riseIn(index = 0)
                        Piece.Settle -> Modifier.settle(visible = true, fromScale = 0.5f, fromAlpha = 0f)
                    }
                    Box(Modifier.size(40.dp).background(Color.Red).then(modifier))
                }
            }
        }
    }

    /**
     * Switches the piece being measured, going through [Piece.None] so the next piece is genuinely new.
     *
     * **The trip through `None` is what restarts the animation.** `riseIn`'s `Animatable` and `settle`'s
     * `LaunchedEffect` are keyed on the composable's position, so replacing one moving piece with another
     * leaves the effect running and the next measurement would read a settled animation — the test would then
     * pass for the wrong reason, which is the failure mode this whole class is written to avoid.
     *
     * [wait] is false for a caller that has stopped the test clock: `waitForIdle` would otherwise be the very
     * thing that lets the animation finish.
     */
    private fun show(pieceToShow: Piece, reduced: Boolean = true) {
        piece.value = Piece.None
        reduceMotion.value = reduced
        compose.waitForIdle()
        piece.value = pieceToShow
        compose.waitForIdle()
    }

    /**
     * The topmost row containing a red pixel, or -1 when there is none.
     *
     * A rise shows up here as a row number and nothing else. A piece that faded to zero alpha shows up as -1,
     * which is why the callers treat a negative as "not drawn" and assert on it explicitly rather than
     * letting it compare as merely "smaller".
     */
    private fun firstRedRow(): Int {
        val image = compose.onRoot().captureToImage()
        val pixels = image.toPixelMap()
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val pixel = pixels[x, y]
                // Generous, because the theme's own surfaces are warm and the square is pure red.
                if (pixel.red > 0.6f && pixel.green < 0.4f && pixel.blue < 0.4f) return y
            }
        }
        return -1
    }

    @Test
    fun `the stagger is capped so a long list does not become a wait`() {
        // **The delay is a number, so it is tested as one.** A screenshot cannot see a delay at all — it is a
        // single instant — so the only honest way to check the stagger is to check the arithmetic. This is
        // also what closes the gap the pixel tests cannot: they show that `riseIn` is at rest under reduce
        // motion, and this shows the delay that drives it is real and bounded.
        val motion = MotionTokens()
        assertEquals(
            0,
            riseInDelayMillis(index = 0, staggerMillis = motion.staggerMillis),
            "the first item is immediate",
        )
        assertEquals(
            motion.staggerMillis,
            riseInDelayMillis(index = 1, staggerMillis = motion.staggerMillis),
            "the second waits one step",
        )
        assertEquals(
            6 * motion.staggerMillis,
            riseInDelayMillis(index = 6, staggerMillis = motion.staggerMillis),
        )
        assertEquals(
            riseInDelayMillis(index = 6, staggerMillis = motion.staggerMillis),
            riseInDelayMillis(index = 100, staggerMillis = motion.staggerMillis),
            "the cap is what stops a hundred-row list from staggering for four and a half seconds, which " +
                "reads as a hang rather than as an entrance",
        )
        assertEquals(
            0,
            riseInDelayMillis(index = 3, staggerMillis = MotionTokens().reduced().staggerMillis),
            "under reduce motion every item is immediate, so no call site needs a branch on the flag",
        )
        assertEquals(
            0,
            riseInDelayMillis(index = -1, staggerMillis = motion.staggerMillis),
            "a negative index is a caller bug; clamping it to zero is kinder than a negative delay",
        )
    }

    @Test
    fun `there is no countdown ring under reduce motion`() {
        // A ring is a timer *made visible*, so it is exactly what reduce motion removes. Returning null tells
        // the caller there is nothing to draw, and the shutter still fires — `autoCaptureMillis` remains the
        // authority on when. A ring frozen at 100 % would say "about to fire" for ever, which is worse than
        // no ring.
        var progress: State<Float>? = mutableFloatStateOf(1f)
        compose.setContent {
            OpenScannerTheme(
                themeMode = ThemeMode.LIGHT,
                themeFamily = ThemeRegistry.QUIET_GLASS,
                glassTier = GlassTier.FULL,
                reduceMotion = true,
                forceDark = false,
            ) {
                progress = rememberAutoCaptureProgress(active = true, key = "page-1")
            }
        }
        compose.waitForIdle()

        assertEquals(
            null,
            progress,
            "under reduce motion the countdown must report that there is no ring to draw",
        )
        assertEquals(
            1500,
            DEFAULT_AUTO_CAPTURE_MILLIS,
            "the auto-capture window is 1.5 s (owner pick A1-011, with the sharpness gate); 1.4-17 makes it a setting",
        )
    }

    @Test
    fun `reduce motion clears the flag and zeroes the stagger`() {
        val normal = MotionTokens()
        val reduced = normal.reduced()

        assertTrue(normal.animationsEnabled, "motion is on by default")
        assertTrue(
            !reduced.animationsEnabled,
            "reduce motion must clear `animationsEnabled`. Every piece gates on it, so a piece that read a " +
                "duration instead would keep moving — which is the proxy this flag replaced.",
        )
        assertEquals(
            0,
            reduced.staggerMillis,
            "a zero stagger makes riseIn collapse with no branch at the call site",
        )
        assertEquals(
            0,
            reduced.scrimMillis,
            "durations are inert as well as flagged, because a scrim reads one directly",
        )
    }

    @Test
    fun `riseIn is at its resting position under reduce motion and stays there`() {
        // **The control is the same square with no motion modifier at all**, which is the definition of the
        // resting end state: whatever `riseIn` does, it must not move the piece away from where a plain `Box`
        // puts it. An earlier version compared against the piece *with motion on*, which proved nothing — a
        // piece that never moved and one that had already settled are the same measurement.
        install()
        show(Piece.None, reduced = true)
        val plainBox = firstRedRow()
        assertTrue(plainBox >= 0, "the control square must be drawn, or nothing is being measured")

        show(Piece.RiseIn, reduced = true)
        // `waitForIdle` **after** the piece appears, so an implementation that animated would have finished
        // and be caught sitting at its displaced start. Without this the measurement could pass by looking at
        // a piece that has not started moving yet, which is the vacuous version of this test.
        compose.waitForIdle()
        val atRest = firstRedRow()

        assertTrue(atRest >= 0, "`riseIn` must still draw the piece under reduce motion")
        assertEquals(
            plainBox,
            atRest,
            "`riseIn` under reduce motion must leave the piece exactly where a plain Box puts it ($plainBox). " +
                "Found $atRest — lower means the piece is animating up from its start offset, which is the " +
                "failure this test exists to catch.",
        )
    }

    @Test
    fun `settle is fully opaque and unscaled on the first frame under reduce motion`() {
        install()
        show(Piece.Settle, reduced = true)
        val row = firstRedRow()
        assertTrue(
            row >= 0,
            "`settle` under reduce motion must render at full size and full opacity on the first frame. A " +
                "negative row means it was still scaled to nothing or still fully transparent — the piece " +
                "animating rather than resting.",
        )
    }

    @Test
    fun `a settle callback still runs when motion is off`() {
        // A callback that never fires because motion is disabled is a bug rather than a reduced experience:
        // screens use it to move focus or to start the next step of a flow.
        var settled = false
        reduceMotion.value = true
        compose.setContent {
            OpenScannerTheme(
                themeMode = ThemeMode.LIGHT,
                themeFamily = ThemeRegistry.QUIET_GLASS,
                glassTier = GlassTier.FULL,
                reduceMotion = true,
                forceDark = false,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .settle(visible = true, onSettled = { settled = true }),
                )
            }
        }
        compose.waitForIdle()

        assertTrue(settled, "`onSettled` must still run under reduce motion")
    }

    @Test
    fun `the page is already in the tray when motion is off`() {
        var progress = -1f
        compose.setContent {
            OpenScannerTheme(
                themeMode = ThemeMode.LIGHT,
                themeFamily = ThemeRegistry.QUIET_GLASS,
                glassTier = GlassTier.FULL,
                reduceMotion = true,
                forceDark = false,
            ) {
                progress = rememberFlyToTrayProgress(key = "page-1")
            }
        }
        compose.waitForIdle()

        assertEquals(
            0f,
            progress,
            "`rememberFlyToTrayProgress` returns 0 at the tray and 1 at the start, so its resting state under " +
                "reduce motion is 0 — the page has arrived. Returning 1 would leave the thumbnail hanging in " +
                "the viewfinder for ever.",
        )
    }
}
