// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * The versions of everything that can change a rendered page (ARD 7.4).
 *
 * A render cache key is `sha256(recipe || originalHash || engineVersion)`, so bumping any of these
 * invalidates the affected caches lazily instead of shipping a wrong-looking page. They live in the
 * model because the recipe and the cache key are model concepts; an engine reads its own constant
 * and never writes one.
 */
object EngineVersions {
    /** Classic quad detector: Hough lines plus perimeter scoring. */
    const val DETECTOR_CLASSIC = "det-classic-1"

    /** Learned corner-heatmap detector; absent until its model ships (Phase 6). */
    const val DETECTOR_ML = "det-ml-0"

    /** Perspective warp and orientation normalisation. */
    const val WARP = "warp-2"

    /** The filter pipeline (Phase 7). */
    const val FILTERS = "filters-2"
    const val COMPOSE = "compose-1"
    const val ROTATE = "rotate-2"

    /** Page-orientation classifier (Phase 7). */
    const val ORIENTATION = "ori-0"

    /** OCR engine and model set (Phase 9). */
    const val OCR = "ocr-0"

    /** The PDF writer (Phase 4). */
    const val PDF = "pdf-0"

    /**
     * The version used when a page has only been captured: the original is the render, so the
     * pipeline's cache key must still be stable and comparable.
     */
    const val CAPTURE_ONLY = "capture-1"
}
