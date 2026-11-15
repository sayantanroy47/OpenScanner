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
        // At 1 pixel a point on screen the region is rendered at 2.5 pixels a point.
        val tile = LoupeRegion.tileFor(page = 2, pointX = 300f, pointY = 400f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.page).isEqualTo(2)
        assertThat(tile.scale).isEqualTo(2.5f)
        assertThat(tile.width).isEqualTo(120)
        assertThat(tile.height).isEqualTo(120)
        // 300 * 2.5 - 60 and 400 * 2.5 - 60.
        assertThat(tile.left).isEqualTo(690)
        assertThat(tile.top).isEqualTo(940)
    }

    @Test
    fun `near the top left corner the square is still centred on the point, so the point is the loupe's centre`() {
        // The point is at 5 pixels from the page's corner at this scale: the square runs past the page, whose far side is white.
        val tile = LoupeRegion.tileFor(page = 0, pointX = 2f, pointY = 2f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.left).isEqualTo(-55)
        assertThat(tile.top).isEqualTo(-55)
        assertThat(tile.width).isEqualTo(120)
        // The centre of the square is the point: left + half the diameter is the point at render scale.
        assertThat(tile.left + 60).isEqualTo(5)
        assertThat(tile.top + 60).isEqualTo(5)
    }

    @Test
    fun `near the bottom right corner the square is still centred on the point`() {
        // 610 by 790 points is 2 points from the page's far edges: at 2.5 pixels a point, 1525 and 1975 pixels.
        val tile = LoupeRegion.tileFor(page = 0, pointX = 610f, pointY = 790f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.left).isEqualTo(1465)
        assertThat(tile.top).isEqualTo(1915)
        assertThat(tile.left + 60).isEqualTo(1525)
        assertThat(tile.top + 60).isEqualTo(1975)
    }

    @Test
    fun `on a left edge the point is the loupe's centre even though the square reaches past the page`() {
        val tile = LoupeRegion.tileFor(page = 0, pointX = 0f, pointY = 300f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.left).isEqualTo(-60)
        assertThat(tile.left + 60).isEqualTo(0)
        assertThat(tile.top).isEqualTo(690)
    }

    @Test
    fun `on a bottom edge the point is the loupe's centre even though the square reaches past the page`() {
        // 792 points is the page's bottom edge: at 2.5 pixels a point, 1980 pixels.
        val tile = LoupeRegion.tileFor(page = 0, pointX = 300f, pointY = 792f, pixelsPerPoint = 1f, diameterPx = 120)
        assertThat(tile.top).isEqualTo(1920)
        assertThat(tile.top + 60).isEqualTo(1980)
    }

    @Test
    fun `a bigger screen scale draws the region at a bigger render scale`() {
        val tile = LoupeRegion.tileFor(page = 0, pointX = 100f, pointY = 100f, pixelsPerPoint = 2f, diameterPx = 100)
        assertThat(tile.scale).isEqualTo(5f)
        assertThat(tile.left).isEqualTo(500 - 50)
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
}
