// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

/**
 * How a page is turned, as the orientation model sees it (FR-EDT-003, M1 1.6-09).
 *
 * @param turnedClockwise how far the page in the picture is turned clockwise from upright: 0, 90, 180 or 270. A page
 *   photographed with the phone on its side is 90 or 270; one held upside down is 180.
 * @param confidence 0-1, the model's own probability for that answer.
 */
data class PageOrientation(val turnedClockwise: Int, val confidence: Float) {
    /** The clockwise turn that makes the page upright again: what goes into the recipe. */
    val correction: Int get() = (FULL_TURN - turnedClockwise) % FULL_TURN

    private companion object {
        const val FULL_TURN = 360
    }
}

/** Decides which way up a page is. */
interface PageOrientationClassifier {
    /** False when the model could not be opened; the caller then leaves the page alone. */
    val isAvailable: Boolean get() = true

    /** The orientation of the page in [page], or null when the classifier cannot say. */
    suspend fun classify(page: LumaImage): PageOrientation?

    /**
     * A second, closer look at a page [classify] called upside down: true when it says so again. The default takes the first word,
     * for a classifier with no closer look to give.
     */
    suspend fun confirmsHalfTurn(page: LumaImage): Boolean = true
}
