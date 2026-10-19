// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfLineEnding

/**
 * The tools of annotate mode (M3 3.3, FR-ANN-001 to FR-ANN-005). A tool says what a gesture on the page does: marks text, draws
 * freehand, drags a shape, places a note, erases, or selects.
 */
enum class AnnotateTool(
    /** What a gesture with the tool is: the drawing it makes, or the edit it asks for. */
    val gesture: AnnotateGesture,
    /** The PDF annotation the tool writes, or null for the tools that only edit (eraser, select). */
    val kind: AnnotationKind?,
    /** The line ending a line made with the tool gets: an arrow for the arrow tool, none otherwise. */
    val lineEnding: PdfLineEnding = PdfLineEnding.NONE,
    /** The opacity a tool starts at when it is chosen: a highlighter lays a translucent colour over the page. The person can change it. */
    val opacity: Float = 1f,
    /** True when the shape the tool draws has a cloudy border (FR-ANN-007). */
    val cloudy: Boolean = false,
    /** True when the text box the tool draws gets a leader line, a callout (FR-ANN-007). */
    val callout: Boolean = false,
) {
    HIGHLIGHT(AnnotateGesture.TEXT_MARKUP, AnnotationKind.HIGHLIGHT, opacity = HIGHLIGHT_ALPHA),
    UNDERLINE(AnnotateGesture.TEXT_MARKUP, AnnotationKind.UNDERLINE),
    STRIKE_OUT(AnnotateGesture.TEXT_MARKUP, AnnotationKind.STRIKE_OUT),
    SQUIGGLY(AnnotateGesture.TEXT_MARKUP, AnnotationKind.SQUIGGLY),
    INK(AnnotateGesture.FREEHAND, AnnotationKind.INK),
    SMART_INK(AnnotateGesture.FREEHAND, AnnotationKind.INK),
    HIGHLIGHTER(AnnotateGesture.FREEHAND, AnnotationKind.INK, opacity = HIGHLIGHT_ALPHA),
    RECTANGLE(AnnotateGesture.DRAG_SHAPE, AnnotationKind.RECTANGLE),
    CLOUD(AnnotateGesture.DRAG_SHAPE, AnnotationKind.RECTANGLE, cloudy = true),
    ELLIPSE(AnnotateGesture.DRAG_SHAPE, AnnotationKind.ELLIPSE),
    LINE(AnnotateGesture.DRAG_SHAPE, AnnotationKind.LINE),
    ARROW(AnnotateGesture.DRAG_SHAPE, AnnotationKind.LINE, lineEnding = PdfLineEnding.OPEN_ARROW),
    POLYLINE(AnnotateGesture.POLY, AnnotationKind.POLYLINE),
    POLYGON(AnnotateGesture.POLY, AnnotationKind.POLYGON),
    NOTE(AnnotateGesture.TAP, AnnotationKind.NOTE),
    TEXT(AnnotateGesture.DRAG_OR_TAP, AnnotationKind.FREE_TEXT),
    CALLOUT(AnnotateGesture.DRAG_OR_TAP, AnnotationKind.FREE_TEXT, callout = true),
    LINK(AnnotateGesture.DRAG_SHAPE, AnnotationKind.LINK),
    IMAGE(AnnotateGesture.PLACE_IMAGE, AnnotationKind.STAMP),
    STAMP(AnnotateGesture.PLACE_STAMP, AnnotationKind.STAMP),
    VOICE(AnnotateGesture.PLACE_VOICE, AnnotationKind.FILE_ATTACHMENT),
    ERASER(AnnotateGesture.ERASE, null),
    SELECT(AnnotateGesture.SELECT, null),
    ;

    /** True when the tool writes markup on text, which needs the page's characters. */
    val isTextMarkup: Boolean get() = gesture == AnnotateGesture.TEXT_MARKUP

    /** True when the tool writes a shape the person can resize once it is drawn. */
    val isResizable: Boolean get() = kind in RESIZABLE_KINDS

    /** True when the tool writes a closed shape, which can take a fill. */
    val isClosedShape: Boolean get() = kind in CLOSED_KINDS

    companion object {
        /** How much a freehand highlighter lets the page show through. */
        const val HIGHLIGHT_OPACITY: Float = HIGHLIGHT_ALPHA

        /** The narrowest a highlighter stroke is, in points: a highlighter that is thinner than a pen reads as a pen. */
        const val HIGHLIGHTER_MIN_WIDTH: Float = 10f

        /** The kinds a person can drag to a new size. */
        val RESIZABLE_KINDS: Set<AnnotationKind> = setOf(AnnotationKind.RECTANGLE, AnnotationKind.ELLIPSE, AnnotationKind.FREE_TEXT)

        /** The shapes that enclose an area, and so can be filled. */
        val CLOSED_KINDS: Set<AnnotationKind> = setOf(AnnotationKind.RECTANGLE, AnnotationKind.ELLIPSE, AnnotationKind.POLYGON)

        /** The width a picture is placed at, in points; its height follows its shape. */
        const val PICTURE_WIDTH: Float = 160f
    }
}

/** What a gesture with a tool does on the page. */
enum class AnnotateGesture {
    /** Drag across text to mark it. */
    TEXT_MARKUP,

    /** Draw a stroke; the points follow the pen. */
    FREEHAND,

    /** Drag from one corner to the other: the shape's bounds. */
    DRAG_SHAPE,

    /** Tap where the item goes. */
    TAP,

    /** Drag to draw a box for the text, or tap to put a default-sized one. */
    DRAG_OR_TAP,

    /** Drag or tap over annotations to remove them. */
    ERASE,

    /** Tap to select an annotation, drag it to move it, or drag its corner to resize it. */
    SELECT,

    /** Each tap adds a vertex; a polygon closes when the person taps its first vertex, and either one is finished by a button. */
    POLY,

    /** Tap where a picture chosen from the photo picker goes. */
    PLACE_IMAGE,

    /** Tap where the chosen stamp goes, with its dynamic tokens filled in (FR-ANN-011). */
    PLACE_STAMP,

    /** Tap where a voice comment is recorded and pinned (FR-ANN-010). */
    PLACE_VOICE,
}

/** How much a highlighter lets the page show through. Top level, because an enum's entries are built before its companion object. */
private const val HIGHLIGHT_ALPHA: Float = 0.4f
