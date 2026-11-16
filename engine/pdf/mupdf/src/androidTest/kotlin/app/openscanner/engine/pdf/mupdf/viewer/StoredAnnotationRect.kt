// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * The box MuPDF stores for an annotation the app writes, from the box it was asked for. MuPDF draws each annotation's appearance
 * when it is written, and for some kinds the appearance sets the box (pdf-appearance.c in MuPDF 1.28.5); the round-trip tests
 * check the box against this, not against the box asked for, which is what the file holds for those kinds.
 */
internal object StoredAnnotationRect {
    /** The width and height of MuPDF's drawing of a standard (rubber) stamp, in its own units. */
    private const val STAMP_WIDTH = 190f
    private const val STAMP_HEIGHT = 50f

    /**
     * The box [annotation] must come back with, or null when MuPDF derives it from other geometry (a line's ends and arrow, a
     * markup's quads, an ink's strokes, a cloud's bulges, a callout's leader).
     *
     * - A note and a voice comment are drawn as MuPDF's icon: a square of the box's shorter side kept between 10 and 20 points,
     *   at the box's top-left corner (pdf_write_icon_appearance).
     * - A standard stamp keeps the proportions of its drawing, 190 by 50, as large as fits the box and centred in it
     *   (pdf_write_stamp_appearance_rubber). A picture stamp keeps its box.
     * - A box kind keeps the box it is given; so does a link, which has no appearance of its own.
     */
    fun requested(annotation: PdfAnnotation): PdfRect? {
        val r = annotation.rect
        val width = r.right - r.left
        val height = r.bottom - r.top
        return when (annotation.kind) {
            AnnotationKind.NOTE, AnnotationKind.FILE_ATTACHMENT -> {
                val side = minOf(width, height).coerceIn(10f, 20f)
                PdfRect(r.left, r.top, r.left + side, r.top + side)
            }

            AnnotationKind.STAMP -> {
                if (annotation.image != null) {
                    r
                } else {
                    val xs = width / STAMP_WIDTH
                    val ys = height / STAMP_HEIGHT
                    val cx = (r.left + r.right) / 2f
                    val cy = (r.top + r.bottom) / 2f
                    if (xs > ys) {
                        PdfRect(cx - STAMP_WIDTH / 2f * ys, r.top, cx + STAMP_WIDTH / 2f * ys, r.bottom)
                    } else {
                        PdfRect(r.left, cy - STAMP_HEIGHT / 2f * xs, r.right, cy + STAMP_HEIGHT / 2f * xs)
                    }
                }
            }

            AnnotationKind.RECTANGLE, AnnotationKind.ELLIPSE -> {
                r.takeUnless { annotation.cloudy }
            }

            AnnotationKind.FREE_TEXT -> {
                r.takeIf { annotation.callout.isEmpty() }
            }

            AnnotationKind.LINK -> {
                r
            }

            else -> {
                null
            }
        }
    }
}
