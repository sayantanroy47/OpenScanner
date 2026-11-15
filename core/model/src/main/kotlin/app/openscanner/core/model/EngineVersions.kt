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

    /**
     * The learned still detector's outline. det-ml-1 (2026-11-05, audit3 S7): a still's outline is read again in the page's
     * straightened frame and put on the paper's edge (EdgeSnap), and an outline with no page's shape is not offered (OutlineShape).
     * Outlines are found once, at capture or import, so nothing already kept changes.
     * det-ml-2 (2026-11-15, round 4 S8): page_mask_v2 judges the first look and the look again on its crop, EdgeSnap reads the
     * page's polarity (a picture printed along an edge is no longer cut), the narrow line-fit band is 0.035, and the outline check
     * also uses how far the first look's candidates disagreed. det-ml-3 (2026-11-15, round 4 S9): on a page that fills under a
     * quarter of the picture, the line fit and EdgeSnap read which side is paper from the few pixels either side of the line,
     * not from the band's inner part, which on a narrow-margin page is print (the side used to land on the print block).
     * det-ml-4 (2026-11-15, round 4 S10): a picture that already is the page (a scan, print running to the border) is kept whole
     * (PageBorder): the outline used to land inside such a page and cut its text. The same day, after the device pass DT5: an
     * outline over half the picture reads the paper's level from the whole side, so a scan with printed pictures along the
     * outline is kept whole on the phone's own decode too (no build with the earlier det-ml-4 rule was released).
     */
    const val DETECTOR_ML = "det-ml-4"

    /**
     * Perspective warp and orientation normalisation. warp-3: a page renders at its native size, with the new aspect bound, so
     * renders made under warp-2 at the old fixed 2,480 px width are made again (S1-C03). warp-4 (2026-11-05, audit3 S7): a page
     * with no recorded focal length whose corners give none a phone can have is shaped with a typical phone's, so its height can
     * change and renders made under warp-3 are made again.
     */
    const val WARP = "warp-4"

    /**
     * The filter pipeline (Phase 7). filters-4 (2026-11-05, audit3 S6): the whiten black point is capped at half the paper,
     * B&W no longer blackens a hand's shadow, and Auto chooses its look from the page's own lighting, so renders are made again.
     * filters-5 (2026-11-05, audit3 SH1): Magic Color and Lighten divide out the shadow model's lighting first, so hand and
     * book-gutter shadows leave colour scans. filters-6 (same day, SH1 round 2): the shadow model's lift no longer tints the
     * paper, multiplies colour noise or leaves a bright rim beside dark blocks, so renders made under filters-5 are made again.
     * filters-7 (same day, audit3 SH2): the colour looks keep a coloured page's colours (a red cover no longer turns pink),
     * so renders made under filters-6 are made again. filters-8 (2026-11-15, round 4 F1): Whiteboard and Receipt divide out the
     * shadow model's lighting first, B&W keeps soft stroke edges on clean white paper (one-bit exports keep the hard threshold),
     * Auto no longer picks Receipt for a wide page or B&W for a grey photograph, and the small-angle deskew turns a page only
     * when all four quarters of it agree, so renders made under filters-7 are made again. filters-9 (2026-11-15, round 4 F2):
     * B&W sharpens strokes before its soft threshold, so small dense print (kanji, newspaper type) blots and breaks less.
     */
    const val FILTERS = "filters-9"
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
