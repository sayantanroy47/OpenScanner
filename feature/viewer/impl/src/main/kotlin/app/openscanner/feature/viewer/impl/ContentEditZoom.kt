// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.geometry.Offset

/** The least zoom of the content editor's page: 1 is the page fitted to the width of the box it is shown in. */
internal const val CONTENT_EDIT_MIN_ZOOM: Float = 1f

/** The most zoom of the content editor's page. */
internal const val CONTENT_EDIT_MAX_ZOOM: Float = 5f

/** What one press of a zoom button multiplies the zoom by. */
internal const val CONTENT_EDIT_ZOOM_STEP: Float = 1.5f

/** From this zoom the page is asked for again, sharper, so a zoomed page is not a blur. */
internal const val CONTENT_EDIT_SHARP_ZOOM: Float = 1.5f

/** Fingers closer than this many pixels give no zoom: the distance between them is too small to divide by. */
private const val MIN_FINGER_SPAN_PX: Float = 1f

/**
 * How the content editor shows its page: [zoom] times the page's fitted size, moved by ([panX], [panY]) pixels from the top-left
 * corner of its box. [pageIndex] is the page the view is for; a view kept for another page is the fitted view ([forPage]).
 *
 * Box points are in pixels of the box. Page points are in PDF points from the page's top-left corner. The two are linked by the fitted
 * scale ([contentEditFitScale]) and this zoom and pan, so a tap, a redaction box and the drawn marker agree at every zoom.
 */
internal data class ContentEditView(
    val pageIndex: Int = 0,
    val zoom: Float = CONTENT_EDIT_MIN_ZOOM,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    /** This view when it is for [index]; the fitted view of [index] otherwise, so a page that is shown starts fitted. */
    fun forPage(index: Int): ContentEditView = if (pageIndex == index) this else ContentEditView(pageIndex = index)

    /**
     * The page point under the box point ([x], [y]). At 1x with no pan it is exactly x / [fitScale], which is what the screen did before
     * it could zoom.
     */
    fun toPage(x: Float, y: Float, fitScale: Float): Offset {
        val scale = fitScale * zoom
        return Offset((x - panX) / scale, (y - panY) / scale)
    }

    /** The box point of the page point ([pageX], [pageY]). At 1x with no pan it is exactly pageX * [fitScale]. */
    fun toScreen(pageX: Float, pageY: Float, fitScale: Float): Offset {
        val scale = fitScale * zoom
        return Offset(pageX * scale + panX, pageY * scale + panY)
    }

    /** A length in the page's points, as pixels on the screen at this zoom. Stroke widths are not zoomed; only the page's lengths are. */
    fun length(pageLength: Float, fitScale: Float): Float = pageLength * fitScale * zoom

    /**
     * The view after a pinch step. The zoom is multiplied by [factor] and kept between the least and the most zoom. The page point under
     * [from] (the middle of the fingers before the step) moves to [to] (the middle now), so the page turns and moves under the fingers.
     * The pan is then kept inside the page's bounds. Nothing changes when the box has no size yet.
     */
    fun pinched(
        factor: Float,
        from: Offset,
        to: Offset,
        boxWidthPx: Float,
        boxHeightPx: Float,
        fitScale: Float,
    ): ContentEditView {
        if (fitScale <= 0f) return this
        val newZoom = (zoom * factor).coerceIn(CONTENT_EDIT_MIN_ZOOM, CONTENT_EDIT_MAX_ZOOM)
        val anchor = toPage(from.x, from.y, fitScale)
        val scale = fitScale * newZoom
        return copy(
            zoom = newZoom,
            panX = to.x - anchor.x * scale,
            panY = to.y - anchor.y * scale,
        ).clampedTo(boxWidthPx, boxHeightPx)
    }

    /** The view after a press of a zoom button: the zoom is multiplied by [factor] about the middle of the box. */
    fun zoomedAboutCentre(factor: Float, boxWidthPx: Float, boxHeightPx: Float, fitScale: Float): ContentEditView {
        val centre = Offset(boxWidthPx / 2f, boxHeightPx / 2f)
        return pinched(factor, centre, centre, boxWidthPx, boxHeightPx, fitScale)
    }

    /**
     * The pan kept inside the page's bounds: the page's edges never come in from the box's edges. At 1x the page fills the box, so there
     * is no pan at all, and the zoom is kept between the least and the most.
     */
    fun clampedTo(boxWidthPx: Float, boxHeightPx: Float): ContentEditView {
        val z = zoom.coerceIn(CONTENT_EDIT_MIN_ZOOM, CONTENT_EDIT_MAX_ZOOM)
        return copy(
            zoom = z,
            panX = panX.coerceIn(boxWidthPx * (1f - z), 0f),
            panY = panY.coerceIn(boxHeightPx * (1f - z), 0f),
        )
    }
}

/** The screen pixels per PDF point at 1x: the box's width over the page's width, the scale the page was always drawn at. */
internal fun contentEditFitScale(boxWidthPx: Float, pageWidthPt: Float): Float = boxWidthPx / pageWidthPt

/**
 * One step of a two-finger gesture: how much the distance between the fingers grew ([factor], 1 when it did not change), and the
 * middle of the fingers before ([from]) and after ([to]) the step.
 */
internal data class ContentEditPinchStep(val factor: Float, val from: Offset, val to: Offset)

/** The step from the fingers' previous positions to their current ones. Fingers too close together give no zoom, only a pan. */
internal fun contentEditPinchStep(previousA: Offset, previousB: Offset, nowA: Offset, nowB: Offset): ContentEditPinchStep {
    val before = (previousB - previousA).getDistance()
    val after = (nowB - nowA).getDistance()
    val factor = if (before >= MIN_FINGER_SPAN_PX && after >= MIN_FINGER_SPAN_PX) after / before else 1f
    return ContentEditPinchStep(factor = factor, from = middle(previousA, previousB), to = middle(nowA, nowB))
}

private fun middle(a: Offset, b: Offset): Offset = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
