// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.crop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The crop editor's geometry and rules (FR-EDT-002).
 *
 * These are the parts of the editor that a user notices immediately when they are wrong - a handle
 * that does not follow the finger, a crop that flips inside out - and they are all testable without a
 * screen, which is why they live outside the composable.
 */
class CropEditorTest {
    private val identity = Quad(
        topLeft = Point(0f, 0f),
        topRight = Point(1f, 0f),
        bottomRight = Point(1f, 1f),
        bottomLeft = Point(0f, 1f),
    )

    /** A 400x300 box holding a 200x200 image: the image is letterboxed horizontally. */
    private val viewport = CropViewport.fit(Size(400f, 300f), imageWidth = 200, imageHeight = 200)

    @Test
    fun `a letterboxed image is centred and keeps its aspect ratio`() {
        // 300 tall, so 300 wide, centred in 400: 50 px of letterbox on each side.
        assertThat(viewport.originX).isWithin(0.01f).of(50f)
        assertThat(viewport.originY).isWithin(0.01f).of(0f)
        assertThat(viewport.width).isWithin(0.01f).of(300f)
        assertThat(viewport.height).isWithin(0.01f).of(300f)
    }

    @Test
    fun `a tall image is letterboxed vertically`() {
        val tall = CropViewport.fit(Size(400f, 300f), imageWidth = 100, imageHeight = 300)

        // 100 wide by 300 tall scaled to fit 300 tall: 100 wide, centred in 400.
        assertThat(tall.width).isWithin(0.01f).of(100f)
        assertThat(tall.height).isWithin(0.01f).of(300f)
        assertThat(tall.originX).isWithin(0.01f).of(150f)
    }

    @Test
    fun `screen and image coordinates are inverses`() {
        val point = Point(0.25f, 0.75f)

        val screen = viewport.toScreen(point)
        val back = viewport.toImage(screen)

        assertThat(back.x).isWithin(0.001f).of(point.x)
        assertThat(back.y).isWithin(0.001f).of(point.y)
    }

    @Test
    fun `a touch outside the image clamps to its edge`() {
        // A corner touch in the letterbox must not resolve to a negative fraction.
        val clamped = viewport.toImage(Offset(-40f, -40f))

        assertThat(clamped.x).isEqualTo(0f)
        assertThat(clamped.y).isEqualTo(0f)
    }

    @Test
    fun `a degenerate box does not divide by zero`() {
        val empty = CropViewport.fit(Size(0f, 0f), imageWidth = 0, imageHeight = 0)

        assertThat(empty.width).isAtLeast(1f)
        assertThat(empty.toImage(Offset(10f, 10f)).x).isEqualTo(1f)
    }

    @Test
    fun `a touch on a corner grabs that corner`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        val handle = CropEditor.handleAt(quad, viewport.toScreen(quad.bottomLeft), viewport, 44f)

        assertThat(handle).isEqualTo(CropHandle.BOTTOM_LEFT)
    }

    @Test
    fun `a touch inside the quad moves the whole crop`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        val handle = CropEditor.handleAt(quad, viewport.toScreen(Point(0.5f, 0.5f)), viewport, 44f)

        assertThat(handle).isEqualTo(CropHandle.BODY)
    }

    @Test
    fun `a stray touch away from the quad grabs nothing`() {
        val quad = Quad(Point(0.4f, 0.4f), Point(0.6f, 0.4f), Point(0.6f, 0.6f), Point(0.4f, 0.6f))

        // Top-left area of the box, which is outside the quad and far from every corner.
        val handle = CropEditor.handleAt(quad, Offset(viewport.originX + 2f, viewport.originY + 2f), viewport, 20f)

        assertThat(handle).isEqualTo(CropHandle.NONE)
    }

    @Test
    fun `the nearest corner wins when two are close together`() {
        // A quad squeezed to a sliver: two corners are inside one fingertip of each other.
        val sliver = Quad(Point(0.4f, 0.4f), Point(0.42f, 0.4f), Point(0.42f, 0.9f), Point(0.4f, 0.9f))

        val handle = CropEditor.handleAt(sliver, viewport.toScreen(sliver.topRight), viewport, 60f)

        assertThat(handle).isEqualTo(CropHandle.TOP_RIGHT)
    }

    @Test
    fun `a corner move is applied`() {
        val moved = CropEditor.moveCorner(identity, CropHandle.TOP_LEFT, Point(0.1f, 0.1f))

        assertThat(moved.topLeft).isEqualTo(Point(0.1f, 0.1f))
        assertThat(moved.topRight).isEqualTo(identity.topRight)
    }

    @Test
    fun `a corner is clamped to the image`() {
        // Clamped to the left edge; clamping onto the bottom-left corner as well would leave a triangle, which is refused.
        val moved = CropEditor.moveCorner(identity, CropHandle.TOP_LEFT, Point(-3f, 0.5f))

        assertThat(moved.topLeft).isEqualTo(Point(0f, 0.5f))
    }

    @Test
    fun `a move that would turn the quad inside out is refused`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        // Dragging the top-left corner past the top-right and below the bottom edge would make a
        // concave shape, whose homography is undefined.
        val attempted = CropEditor.moveCorner(quad, CropHandle.TOP_LEFT, Point(0.95f, 0.95f))

        assertThat(attempted).isEqualTo(quad)
    }

    @Test
    fun `moving the body keeps its shape`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.6f, 0.2f), Point(0.6f, 0.6f), Point(0.2f, 0.6f))

        val moved = CropEditor.moveBody(quad, 0.1f, 0.05f)

        assertThat(moved.topLeft.x).isWithin(0.001f).of(0.3f)
        assertThat(moved.topLeft.y).isWithin(0.001f).of(0.25f)
        // The width and height are unchanged, which is what "move" means.
        assertThat(moved.topRight.x - moved.topLeft.x).isWithin(0.001f).of(0.4f)
        assertThat(moved.bottomLeft.y - moved.topLeft.y).isWithin(0.001f).of(0.4f)
    }

    @Test
    fun `moving the body stops at the frame edge`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.6f, 0.2f), Point(0.6f, 0.6f), Point(0.2f, 0.6f))

        // Far past the right edge: the crop parks against it rather than being squashed.
        val moved = CropEditor.moveBody(quad, 5f, 0f)

        assertThat(moved.topRight.x).isWithin(0.001f).of(1f)
        assertThat(moved.topRight.x - moved.topLeft.x).isWithin(0.001f).of(0.4f)
    }

    @Test
    fun `inside and outside are told apart`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        assertThat(CropEditor.isInside(quad, Point(0.5f, 0.5f))).isTrue()
        assertThat(CropEditor.isInside(quad, Point(0.05f, 0.5f))).isFalse()
        assertThat(CropEditor.isInside(quad, Point(0.9f, 0.9f))).isFalse()
    }

    @Test
    fun `expanding a tight detection grows it around its centre`() {
        val quad = Quad(Point(0.3f, 0.3f), Point(0.7f, 0.3f), Point(0.7f, 0.7f), Point(0.3f, 0.7f))

        val grown = CropEditor.expand(quad, 0.1f)

        // The centre is unchanged and every edge moved outwards by 0.02 on each side.
        assertThat((grown.topLeft.x + grown.topRight.x) / 2f).isWithin(0.001f).of(0.5f)
        assertThat(grown.topLeft.x).isWithin(0.001f).of(0.28f)
        assertThat(grown.bottomRight.x).isWithin(0.001f).of(0.72f)
    }

    @Test
    fun `expanding past the frame clamps instead of overflowing`() {
        val grown = CropEditor.expand(identity, 0.5f)

        assertThat(grown.topLeft).isEqualTo(Point(0f, 0f))
        assertThat(grown.bottomRight).isEqualTo(Point(1f, 1f))
    }

    @Test
    fun `convexity is detected`() {
        assertThat(identity.isConvex()).isTrue()
        val twisted = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.3f), Point(0.3f, 0.8f), Point(0.7f, 0.7f))
        assertThat(twisted.isConvex()).isFalse()
    }

    @Test
    fun `an edge is grabbed at its middle and a corner still wins near the corner`() {
        val box = CropViewport.fit(Size(400f, 400f), imageWidth = 400, imageHeight = 400)
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        // The middle of the top edge, in screen pixels.
        assertThat(CropEditor.handleAt(quad, Offset(200f, 80f), box, grabRadiusPx = 30f)).isEqualTo(CropHandle.TOP)
        // Right at the top-left corner: the corner, not the edge that ends there.
        assertThat(CropEditor.handleAt(quad, Offset(82f, 82f), box, grabRadiusPx = 30f)).isEqualTo(CropHandle.TOP_LEFT)
    }

    @Test
    fun `moving an edge carries both its corners and leaves the other two alone`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        val moved = CropEditor.moveEdge(quad, CropHandle.TOP, deltaX = 0f, deltaY = -0.1f)

        assertThat(moved.topLeft).isEqualTo(Point(0.2f, 0.1f))
        assertThat(moved.topRight).isEqualTo(Point(0.8f, 0.1f))
        assertThat(moved.bottomLeft).isEqualTo(quad.bottomLeft)
        assertThat(moved.bottomRight).isEqualTo(quad.bottomRight)
    }

    @Test
    fun `a drift along an edge does not slide it sideways`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))

        val top = CropEditor.moveEdge(quad, CropHandle.TOP, deltaX = 0.05f, deltaY = -0.1f)
        assertThat(top.topLeft).isEqualTo(Point(0.2f, 0.1f))
        assertThat(top.topRight).isEqualTo(Point(0.8f, 0.1f))

        val left = CropEditor.moveEdge(quad, CropHandle.LEFT, deltaX = -0.1f, deltaY = 0.05f)
        assertThat(left.topLeft).isEqualTo(Point(0.1f, 0.2f))
        assertThat(left.bottomLeft).isEqualTo(Point(0.1f, 0.8f))
    }

    @Test
    fun `an edge dragged through the opposite edge is refused rather than turning the quad inside out`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        assertThat(CropEditor.moveEdge(quad, CropHandle.TOP, 0f, 0.9f)).isEqualTo(quad)
    }

    @Test
    fun `an edge cannot leave the picture`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        val moved = CropEditor.moveEdge(quad, CropHandle.LEFT, deltaX = -0.5f, deltaY = 0f)
        assertThat(moved.topLeft.x).isEqualTo(0f)
        assertThat(moved.bottomLeft.x).isEqualTo(0f)
    }

    @Test
    fun `a corner dragged near a detected corner lands on it`() {
        val detected = listOf(Point(0.1f, 0.1f), Point(0.9f, 0.1f))
        assertThat(CropEditor.snapped(Point(0.105f, 0.098f), detected, radius = 0.03f)).isEqualTo(Point(0.1f, 0.1f))
        assertThat(CropEditor.snapped(Point(0.3f, 0.3f), detected, radius = 0.03f)).isEqualTo(Point(0.3f, 0.3f))
        assertThat(CropEditor.snapped(Point(0.3f, 0.3f), emptyList(), radius = 0.03f)).isEqualTo(Point(0.3f, 0.3f))
    }

    @Test
    fun `a corner dropped on its neighbour is refused rather than leaving a triangle`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        assertThat(CropEditor.moveCorner(quad, CropHandle.TOP_LEFT, Point(0.8f, 0.2f))).isEqualTo(quad)
        assertThat(CropEditor.moveCorner(quad, CropHandle.TOP_LEFT, Point(0.79f, 0.21f))).isEqualTo(quad)
        // Close, but still a page: allowed.
        val moved = CropEditor.moveCorner(quad, CropHandle.TOP_LEFT, Point(0.7f, 0.2f))
        assertThat(moved.topLeft).isEqualTo(Point(0.7f, 0.2f))
    }

    @Test
    fun `an edge pushed onto the opposite edge is refused`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        assertThat(CropEditor.moveEdge(quad, CropHandle.TOP, 0f, 0.595f)).isEqualTo(quad)
    }

    @Test
    fun `a keyboard or TalkBack nudge moves one corner by its step and leaves the others alone`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        val moved = CropEditor.nudgeCorner(quad, CropHandle.BOTTOM_RIGHT, -0.01f, 0.05f)
        assertThat(moved.bottomRight.x).isWithin(1e-6f).of(0.79f)
        assertThat(moved.bottomRight.y).isWithin(1e-6f).of(0.85f)
        assertThat(moved.topLeft).isEqualTo(quad.topLeft)
        assertThat(moved.topRight).isEqualTo(quad.topRight)
        assertThat(moved.bottomLeft).isEqualTo(quad.bottomLeft)
    }

    @Test
    fun `a nudge past the edge of the picture stops there and reports no change`() {
        val quad = Quad(Point(0f, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f))
        // The top left corner is already at the top left of the picture, so a step up or left is refused.
        assertThat(CropEditor.nudgeCorner(quad, CropHandle.TOP_LEFT, -0.01f, 0f)).isEqualTo(quad)
        assertThat(CropEditor.nudgeCorner(quad, CropHandle.TOP_LEFT, 0f, -0.01f)).isEqualTo(quad)
        // A step inwards is taken.
        assertThat(CropEditor.nudgeCorner(quad, CropHandle.TOP_LEFT, 0.01f, 0f).topLeft).isEqualTo(Point(0.01f, 0f))
    }

    @Test
    fun `a nudge that would fold the quad or squeeze a side is refused`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        // Walking the top right corner left, a step at a time, stops at the top left corner's side rather than crossing it.
        var current = quad
        repeat(100) { current = CropEditor.nudgeCorner(current, CropHandle.TOP_RIGHT, -0.01f, 0f) }
        assertThat(current.topRight.x).isGreaterThan(current.topLeft.x)
        assertThat(current.topRight.x - current.topLeft.x).isAtLeast(CropEditor.MIN_SIDE - 1e-4f)
    }

    @Test
    fun `a nudge of an edge handle is ignored, because edges move through moveEdge`() {
        val quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        assertThat(CropEditor.nudgeCorner(quad, CropHandle.TOP, 0.1f, 0.1f)).isEqualTo(quad)
        assertThat(CropEditor.nudgeCorner(quad, CropHandle.BODY, 0.1f, 0.1f)).isEqualTo(quad)
    }
}
