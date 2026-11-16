// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The content editor's zoom and pan: the mapping between the box's points and the page's points, the pinch, the zoom buttons and the
 * bounds of the pan. Pure arithmetic; the gestures themselves are checked on a device.
 */
class ContentEditZoomTest {
    private val box = 400f
    private val boxHeight = 600f
    private val pageWidth = 200f
    private val fit = contentEditFitScale(box, pageWidth) // 2 pixels a point

    private fun assertOffset(actual: Offset, x: Float, y: Float) {
        assertThat(actual.x).isWithin(1e-3f).of(x)
        assertThat(actual.y).isWithin(1e-3f).of(y)
    }

    // ------------------------------------------------------------------ identity at 1x

    @Test
    fun `at 1x with no pan a box point is exactly the point the screen used before zoom`() {
        val view = ContentEditView()

        for (x in listOf(0f, 1f, 37.5f, 199.25f, 400f)) {
            assertThat(view.toPage(x, x / 3f, fit).x).isEqualTo(x / fit)
            assertThat(view.toPage(x, x / 3f, fit).y).isEqualTo((x / 3f) / fit)
        }
    }

    @Test
    fun `at 1x with no pan a page point is exactly the box point the screen drew before zoom`() {
        val view = ContentEditView()

        for (p in listOf(0f, 12.5f, 100f, 299.75f)) {
            assertThat(view.toScreen(p, p * 2f, fit).x).isEqualTo(p * fit)
            assertThat(view.toScreen(p, p * 2f, fit).y).isEqualTo(p * 2f * fit)
        }
    }

    @Test
    fun `at 1x a length is the page length times the fitted scale, as the outline was drawn`() {
        assertThat(ContentEditView().length(37.5f, fit)).isEqualTo(37.5f * fit)
    }

    // ------------------------------------------------------------------ mapping round trip

    @Test
    fun `a page point goes to the box and back at a zoom and a pan`() {
        val view = ContentEditView(zoom = 3.2f, panX = -120.5f, panY = -40.25f)
        val box = view.toScreen(88f, 150f, fit)
        val back = view.toPage(box.x, box.y, fit)

        assertOffset(back, 88f, 150f)
    }

    @Test
    fun `the length of a page line grows with the zoom`() {
        assertThat(ContentEditView(zoom = 4f).length(10f, fit)).isWithin(1e-3f).of(10f * fit * 4f)
    }

    // ------------------------------------------------------------------ pinch keeps the point under the fingers

    @Test
    fun `a pinch about a point keeps the page point under the fingers where it was`() {
        val fingers = Offset(150f, 220f)
        val before = ContentEditView()
        val pagePoint = before.toPage(fingers.x, fingers.y, fit)

        val after = before.pinched(factor = 2f, from = fingers, to = fingers, boxWidthPx = box, boxHeightPx = boxHeight, fitScale = fit)

        assertThat(after.zoom).isWithin(1e-4f).of(2f)
        assertOffset(after.toScreen(pagePoint.x, pagePoint.y, fit), fingers.x, fingers.y)
    }

    @Test
    fun `a pinch that also moves the fingers moves the page with them`() {
        val from = Offset(100f, 100f)
        val to = Offset(130f, 90f)
        val view = ContentEditView(zoom = 2f, panX = -100f, panY = -100f)
        val pagePoint = view.toPage(from.x, from.y, fit)

        val after = view.pinched(factor = 1f, from = from, to = to, boxWidthPx = box, boxHeightPx = boxHeight, fitScale = fit)

        assertOffset(after.toScreen(pagePoint.x, pagePoint.y, fit), to.x, to.y)
    }

    // ------------------------------------------------------------------ bounds

    @Test
    fun `the zoom stays between 1x and 5x`() {
        val centre = Offset(box / 2f, boxHeight / 2f)

        val most = ContentEditView()
            .pinched(factor = 10f, from = centre, to = centre, boxWidthPx = box, boxHeightPx = boxHeight, fitScale = fit)
        val least = most.pinched(factor = 0.01f, from = centre, to = centre, boxWidthPx = box, boxHeightPx = boxHeight, fitScale = fit)

        assertThat(most.zoom).isEqualTo(CONTENT_EDIT_MAX_ZOOM)
        assertThat(least.zoom).isEqualTo(CONTENT_EDIT_MIN_ZOOM)
    }

    @Test
    fun `a pan far up and left stops at the page's far edges, never past them`() {
        val view = ContentEditView(zoom = 2f)

        val moved = view.pinched(
            factor = 1f,
            from = Offset(10f, 10f),
            to = Offset(-5_000f, -5_000f),
            boxWidthPx = box,
            boxHeightPx = boxHeight,
            fitScale = fit,
        )

        assertThat(moved.panX).isEqualTo(box * (1f - 2f))
        assertThat(moved.panY).isEqualTo(boxHeight * (1f - 2f))
    }

    @Test
    fun `a pan far down and right stops at the page's near edges`() {
        val view = ContentEditView(zoom = 2f, panX = -200f, panY = -300f)

        val moved = view.pinched(
            factor = 1f,
            from = Offset(10f, 10f),
            to = Offset(5_000f, 5_000f),
            boxWidthPx = box,
            boxHeightPx = boxHeight,
            fitScale = fit,
        )

        assertThat(moved.panX).isEqualTo(0f)
        assertThat(moved.panY).isEqualTo(0f)
    }

    @Test
    fun `the page is never panned at 1x`() {
        val moved = ContentEditView().pinched(
            factor = 1f,
            from = Offset(10f, 10f),
            to = Offset(90f, 40f),
            boxWidthPx = box,
            boxHeightPx = boxHeight,
            fitScale = fit,
        )

        assertThat(moved.zoom).isEqualTo(CONTENT_EDIT_MIN_ZOOM)
        assertThat(moved.panX).isEqualTo(0f)
        assertThat(moved.panY).isEqualTo(0f)
    }

    @Test
    fun `zooming out to 1x returns the page to its fitted place`() {
        val view = ContentEditView(zoom = 1.4f, panX = -90f, panY = -30f)

        val fitted = view.pinched(
            factor = 0.1f,
            from = Offset(200f, 300f),
            to = Offset(200f, 300f),
            boxWidthPx = box,
            boxHeightPx = boxHeight,
            fitScale = fit,
        )

        assertThat(fitted).isEqualTo(ContentEditView(zoom = CONTENT_EDIT_MIN_ZOOM))
    }

    @Test
    fun `a view with a pan that no longer fits is clamped to the page's bounds`() {
        val view = ContentEditView(zoom = 2f, panX = -900f, panY = 50f)

        val clamped = view.clampedTo(box, boxHeight)

        assertThat(clamped.panX).isEqualTo(-400f)
        assertThat(clamped.panY).isEqualTo(0f)
    }

    // ------------------------------------------------------------------ zoom buttons

    @Test
    fun `a zoom button keeps the middle of the box where it is`() {
        val centre = Offset(box / 2f, boxHeight / 2f)
        val before = ContentEditView()
        val pagePoint = before.toPage(centre.x, centre.y, fit)

        val after = before.zoomedAboutCentre(CONTENT_EDIT_ZOOM_STEP, box, boxHeight, fit)

        assertThat(after.zoom).isWithin(1e-4f).of(CONTENT_EDIT_ZOOM_STEP)
        assertOffset(after.toScreen(pagePoint.x, pagePoint.y, fit), centre.x, centre.y)
    }

    @Test
    fun `zoom out from 1x by a button stays fitted`() {
        val after = ContentEditView().zoomedAboutCentre(1f / CONTENT_EDIT_ZOOM_STEP, box, boxHeight, fit)

        assertThat(after).isEqualTo(ContentEditView(zoom = CONTENT_EDIT_MIN_ZOOM))
    }

    @Test
    fun `a zoom with no box size yet changes nothing`() {
        val view = ContentEditView(zoom = 2f, panX = -10f)

        assertThat(view.zoomedAboutCentre(2f, 0f, 0f, 0f)).isEqualTo(view)
    }

    // ------------------------------------------------------------------ pages and pinch steps

    @Test
    fun `a view kept for another page is the fitted view of the page shown`() {
        val kept = ContentEditView(pageIndex = 2, zoom = 3f, panX = -50f, panY = -20f)

        assertThat(kept.forPage(2)).isEqualTo(kept)
        assertThat(kept.forPage(5)).isEqualTo(ContentEditView(pageIndex = 5))
    }

    @Test
    fun `a pinch step reads the change in the distance between the fingers and the middle of them`() {
        val step = contentEditPinchStep(
            previousA = Offset(0f, 0f),
            previousB = Offset(100f, 0f),
            nowA = Offset(0f, 0f),
            nowB = Offset(200f, 0f),
        )

        assertThat(step.factor).isWithin(1e-5f).of(2f)
        assertOffset(step.from, 50f, 0f)
        assertOffset(step.to, 100f, 0f)
    }

    @Test
    fun `fingers that touch give no zoom step, only a pan`() {
        val step = contentEditPinchStep(
            previousA = Offset(10f, 10f),
            previousB = Offset(10f, 10f),
            nowA = Offset(12f, 10f),
            nowB = Offset(12f, 10f),
        )

        assertThat(step.factor).isEqualTo(1f)
        assertOffset(step.to, 12f, 10f)
    }
}
