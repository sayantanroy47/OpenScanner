// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

/**
 * A part of a page to blacken out, as `[left, top, right, bottom]` fractions of the page (FR-AI-018, FR-SND-018).
 *
 * Fractions rather than pixels for the reason a recogniser's boxes are: the box is found on one render and applied to
 * another size of the same page, so it must not depend on the size of either.
 */
data class RedactRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /** True when the region is inside the page and has area. */
    val isValid: Boolean
        get() = left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && right > left && bottom > top
}
