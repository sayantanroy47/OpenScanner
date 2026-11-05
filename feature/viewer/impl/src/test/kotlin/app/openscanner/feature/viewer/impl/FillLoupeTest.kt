// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FillLoupeTest {
    // ---- throttle --------------------------------------------------------------------------------------------------

    @Test
    fun `the first point always draws the region`() {
        assertThat(LoupeThrottle(thresholdPx = 4f).shouldRender(100f, 200f)).isTrue()
    }

    @Test
    fun `a finger that has not moved more than the step does not draw again`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        assertThat(throttle.shouldRender(100f, 100f)).isTrue()
        assertThat(throttle.shouldRender(100f, 100f)).isFalse()
        assertThat(throttle.shouldRender(102f, 101f)).isFalse()
    }

    @Test
    fun `a move of exactly the step does not draw, and one a little more than it does`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        throttle.shouldRender(0f, 0f)
        assertThat(throttle.shouldRender(4f, 0f)).isFalse()
        assertThat(throttle.shouldRender(4.1f, 0f)).isTrue()
    }

    @Test
    fun `the step is measured across the diagonal too`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        throttle.shouldRender(0f, 0f)
        // 3 and 3 is about 4.24 from the point: more than the step, although each part is less.
        assertThat(throttle.shouldRender(3f, 3f)).isTrue()
    }

    @Test
    fun `small moves are measured from the point the last region was drawn at, so a slow drift draws in the end`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        throttle.shouldRender(0f, 0f)
        assertThat(throttle.shouldRender(1f, 0f)).isFalse()
        assertThat(throttle.shouldRender(2f, 0f)).isFalse()
        assertThat(throttle.shouldRender(3f, 0f)).isFalse()
        assertThat(throttle.shouldRender(5f, 0f)).isTrue()
        // Measured from 5 now, not from 0.
        assertThat(throttle.shouldRender(8f, 0f)).isFalse()
        assertThat(throttle.shouldRender(9.5f, 0f)).isTrue()
    }

    @Test
    fun `a moving finger draws again each time it has gone the step from the last region`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        val drawn = (0..40).map { step -> throttle.shouldRender(step * 2f, 0f) }
        // Every point is 2 px further on: a region every third point, starting at the first.
        assertThat(drawn.count { it }).isEqualTo(14)
        assertThat(drawn.first()).isTrue()
    }

    @Test
    fun `reset makes the next point draw whatever it is`() {
        val throttle = LoupeThrottle(thresholdPx = 4f)
        throttle.shouldRender(10f, 10f)
        assertThat(throttle.shouldRender(10f, 10f)).isFalse()
        throttle.reset()
        assertThat(throttle.shouldRender(10f, 10f)).isTrue()
    }

    // ---- region ----------------------------------------------------------------------------------------------------

    @Test
    fun `the region is drawn at the magnification over the screen's scale`() {
        assertThat(LoupeRegion.renderScale(pixelsPerPoint = 1.5f)).isEqualTo(3.75f)
        assertThat(LOUPE_MAGNIFICATION).isEqualTo(2.5f)
    }

    @Test
    fun `a region in the middle of the page is a square of the loupe's size centred on the point`() {
        // Letter page, 612 by 792 points, at 1 pixel a point on screen: rendered at 2.5 pixels a point.
        val tile = LoupeRegion.tileFor(
            page = 2,
            pointX = 300f,
            pointY = 400f,
            pageWidthPt = 612f,
            pageHeightPt = 792f,
            pixelsPerPoint = 1f,
            diameterPx = 120,
        )
        assertThat(tile.page).isEqualTo(2)
        assertThat(tile.scale).isEqualTo(2.5f)
        assertThat(tile.width).isEqualTo(120)
        assertThat(tile.height).isEqualTo(120)
        // 300 * 2.5 - 60 and 400 * 2.5 - 60.
        assertThat(tile.left).isEqualTo(690)
        assertThat(tile.top).isEqualTo(940)
    }

    @Test
    fun `a point near the top or left edge keeps the square inside the page`() {
        val tile = LoupeRegion.tileFor(0, pointX = 2f, pointY = 1f, pageWidthPt = 612f, pageHeightPt = 792f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.left).isEqualTo(0)
        assertThat(tile.top).isEqualTo(0)
    }

    @Test
    fun `a point near the bottom or right edge keeps the square inside the page`() {
        val tile = LoupeRegion.tileFor(0, pointX = 611f, pointY = 791f, pageWidthPt = 612f, pageHeightPt = 792f, pixelsPerPoint = 1f, diameterPx = 120)
        // The page is 1530 by 1980 pixels at this scale: the square's last pixel is the page's last.
        assertThat(tile.left).isEqualTo(1530 - 120)
        assertThat(tile.top).isEqualTo(1980 - 120)
    }

    @Test
    fun `a page smaller than the loupe at this scale still gives a square in its corner`() {
        val tile = LoupeRegion.tileFor(0, pointX = 5f, pointY = 5f, pageWidthPt = 20f, pageHeightPt = 20f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.left).isEqualTo(0)
        assertThat(tile.top).isEqualTo(0)
        assertThat(tile.width).isEqualTo(120)
    }

    // ---- placement -------------------------------------------------------------------------------------------------------

    @Test
    fun `the loupe hangs above the finger, centred on it`() {
        assertThat(loupeOrigin(fingerX = 100f, fingerY = 400f, diameterPx = 120, gapPx = 16)).isEqualTo(40 to 264)
    }

    @Test
    fun `a finger near the top of the screen puts the loupe below it, so the loupe is not cut off`() {
        assertThat(loupeOrigin(fingerX = 100f, fingerY = 50f, diameterPx = 120, gapPx = 16)).isEqualTo(40 to 66)
    }

    @Test
    fun `a loupe that just fits above the finger stays above it`() {
        assertThat(loupeOrigin(fingerX = 100f, fingerY = 136f, diameterPx = 120, gapPx = 16)).isEqualTo(40 to 0)
    }

    @Test
    fun `a bigger screen scale draws the region at a bigger render scale`() {
        val tile = LoupeRegion.tileFor(0, pointX = 100f, pointY = 100f, pageWidthPt = 612f, pageHeightPt = 792f, pixelsPerPoint = 2f, diameterPx = 100)
        assertThat(tile.scale).isEqualTo(5f)
        assertThat(tile.left).isEqualTo(500 - 50)
    }
}
