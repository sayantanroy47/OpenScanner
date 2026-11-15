// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.crop

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Where the crop editor's loupe looks, and where its crosshair is (R02-002): the crosshair must sit on the handle, also when the
 * window is held inside the picture at an edge.
 */
class LoupeWindowTest {
    @Test
    fun `away from the edges the window is centred on the handle and so is the crosshair`() {
        val window = loupeWindow(Point(0.5f, 0.4f), halfWidth = 0.1f, halfHeight = 0.05f)

        assertThat(window.left).isWithin(1e-6f).of(0.4f)
        assertThat(window.right).isWithin(1e-6f).of(0.6f)
        assertThat(window.top).isWithin(1e-6f).of(0.35f)
        assertThat(window.bottom).isWithin(1e-6f).of(0.45f)
        assertThat(window.crossX).isWithin(1e-6f).of(0.5f)
        assertThat(window.crossY).isWithin(1e-6f).of(0.5f)
    }

    @Test
    fun `a corner on the picture's top left edge is shown at the window's top left, not at its centre`() {
        val window = loupeWindow(Point(0f, 0f), halfWidth = 0.1f, halfHeight = 0.08f)

        assertThat(window.left).isEqualTo(0f)
        assertThat(window.top).isEqualTo(0f)
        assertThat(window.crossX).isEqualTo(0f)
        assertThat(window.crossY).isEqualTo(0f)
    }

    @Test
    fun `a handle near the bottom right edge keeps the window inside the picture and the crosshair on the handle`() {
        val window = loupeWindow(Point(0.97f, 0.95f), halfWidth = 0.1f, halfHeight = 0.1f)

        assertThat(window.right).isWithin(1e-6f).of(1f)
        assertThat(window.bottom).isWithin(1e-6f).of(1f)
        // The handle is 0.17 into a window 0.2 wide that starts at 0.8: 85 % across, not the middle.
        assertThat(window.crossX).isWithin(1e-4f).of(0.85f)
        assertThat(window.crossY).isWithin(1e-4f).of(0.75f)
    }

    @Test
    fun `a window as wide as the picture shows all of it with the crosshair on the handle`() {
        val window = loupeWindow(Point(0.3f, 0.5f), halfWidth = 0.5f, halfHeight = 0.5f)

        assertThat(window.left).isEqualTo(0f)
        assertThat(window.right).isEqualTo(1f)
        assertThat(window.crossX).isWithin(1e-6f).of(0.3f)
    }
}
