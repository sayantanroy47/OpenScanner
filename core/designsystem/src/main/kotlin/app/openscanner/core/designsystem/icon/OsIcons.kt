// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The Fold icon family (idea board 01): OpenScanner's own line icons on a 24-unit grid, 1.75 stroke, round caps and
 * joins, never boxed (PRD §12).
 *
 * ## What makes them one family
 *
 * Every page-shaped glyph has a **dog-eared corner**, and every icon carries at most **one saffron detail** that only
 * lights up when the icon is active: the filled fold of a page, the scan beam, the paper plane's wing, the slider
 * knobs. [OsIcon] draws that detail in the accent; a plain Material `Icon` tints everything one colour, and the
 * details that are only for the active state stay invisible, so both renderers give a correct picture.
 *
 * ## The parts are named
 *
 * Paths and groups carry names so [OsIcon] can recolour and animate them through `VectorConfig` without rebuilding
 * the vector (idea board 02, "icons that move"):
 *
 * - `ink` — an ordinary stroke in the tint;
 * - `trim` — an ink stroke that can draw itself (the check);
 * - `spark` — a stroke drawn in ink at rest and in the accent when active;
 * - `sparkFill` — a fill that exists only while active (alpha 0 otherwise);
 * - `knob` — a filled dot in ink, the accent when active;
 * - groups (`root`, `lid`, `beam`, `plane`, `front`, `back`, `k1`, `k2`, …) are what the motions move.
 */
object OsIcons {
    val Search: ImageVector by lazy {
        fold("Search") {
            group("lens", pivotX = 10.5f, pivotY = 10.5f) {
                ink("M4 10.5a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0 -13 0z")
                spark("M8 9.5h5M8 12.3h3")
            }
            ink("m15.5 15.5 4.5 4.5")
        }
    }

    val Library: ImageVector by lazy {
        fold("Library") {
            group("back") { ink("M9 5.5V5a2 2 0 0 1 2-2h5.5L20 6.5V15a2 2 0 0 1-2 2h-0.5") }
            group("front") {
                ink("M13 7H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h8.5a2 2 0 0 0 2-2v-7z")
                ink("M13 7v4.2a0.8 0.8 0 0 0 0.8 0.8h2.7")
                sparkFill("M13 7v4.2a0.8 0.8 0 0 0 0.8 0.8h2.7z")
            }
        }
    }

    val Settings: ImageVector by lazy {
        fold("Settings") {
            ink("M4 7h16M4 17h16")
            group("k1") { knob("M13 7a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0z") }
            group("k2") { knob("M6.6 17a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0z") }
        }
    }

    val Scan: ImageVector by lazy {
        fold("Scan") {
            ink("M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2")
            group("beam") { spark("M7.5 12h9") }
        }
    }

    val Flash: ImageVector by lazy {
        fold("Flash") {
            ink("M13 3 5.5 13.5H11L10 21l7.5-10.5H12z")
            sparkFill("M13 3 5.5 13.5H11L10 21l7.5-10.5H12z")
        }
    }

    val Close: ImageVector by lazy { fold("Close") { ink("M6 6l12 12M18 6 6 18") } }

    /** Three dots: the overflow button that opens a menu of the less common actions (phase 3.5 reachability). */
    val More: ImageVector by lazy { fold("More") { ink("M5 12h.01M12 12h.01M19 12h.01") } }

    val ChevronRight: ImageVector by lazy { fold("ChevronRight", mirror = true) { ink("m9.5 6 6 6-6 6") } }

    val Back: ImageVector by lazy { fold("Back", mirror = true) { ink("m14.5 6-6 6 6 6") } }

    val Rotate: ImageVector by lazy {
        fold("Rotate") {
            ink("M20 11a8 8 0 1 0-2.3 5.7")
            ink("M20 5v6h-6")
            group("page", pivotX = 12f, pivotY = 11f) { spark("M10 8.5h2.6l1.4 1.4v3.6h-4z") }
        }
    }

    val Crop: ImageVector by lazy {
        fold("Crop") {
            group("a") { ink("M7 3v12a2 2 0 0 0 2 2h12") }
            group("b") { ink("M17 21V9a2 2 0 0 0-2-2H3") }
        }
    }

    val Camera: ImageVector by lazy {
        fold("Camera") {
            ink(
                "M3.5 8.5A2.5 2.5 0 0 1 6 6h1.8l1.7-2.2h5L16.2 6H18a2.5 2.5 0 0 1 2.5 2.5v8A2.5 2.5 0 0 1 18 19H6" +
                    "a2.5 2.5 0 0 1-2.5-2.5z",
            )
            group("iris", pivotX = 12f, pivotY = 12.5f) { ink("M8.5 12.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z") }
            spark("M17 9.2h0.01")
        }
    }

    val Delete: ImageVector by lazy {
        fold("Delete") {
            group("lid", pivotX = 4f, pivotY = 7f) { ink("M4 7h16M9.5 7V5a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1v2") }
            ink("M6 7l1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12")
            spark("M10 11v6M14 11v6")
        }
    }

    val Add: ImageVector by lazy { fold("Add") { ink("M12 5v14M5 12h14") } }

    val Check: ImageVector by lazy { fold("Check") { trim("m5 12.5 4.5 4.5L19 7.5") } }

    val Copy: ImageVector by lazy {
        fold("Copy") {
            ink("M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2")
            group("front") { ink("M10 8h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-8a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z") }
        }
    }

    /** A folder: the library's tree and the folder picker (M2 2.1). */
    val Folder: ImageVector by lazy {
        fold("Folder") {
            ink("M3.5 7.5a2 2 0 0 1 2-2h3.6l2 2.2h7.4a2 2 0 0 1 2 2v7.8a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z")
        }
    }

    /** A tag: the tag picker (M2 2.1). */
    val Tag: ImageVector by lazy {
        fold("Tag") {
            ink("M4 4.5v6.2l8.6 8.6a1.8 1.8 0 0 0 2.5 0l4.4-4.4a1.8 1.8 0 0 0 0-2.5L10.5 4H4.5")
            spark("M8 8h0.01")
        }
    }

    /** A pin: pinning a document to the top of the library (M2 2.1). */
    val Pin: ImageVector by lazy {
        fold("Pin") {
            ink("M9 4h6l-1 5 3 3v1H7v-1l3-3z")
            ink("M12 13v7")
        }
    }

    /** The grid layout of the library (M2 2.1). */
    val Grid: ImageVector by lazy {
        fold("Grid") {
            ink("M4 4h6.5v6.5H4zM13.5 4H20v6.5h-6.5zM4 13.5h6.5V20H4zM13.5 13.5H20V20h-6.5z")
        }
    }

    /** The list layout of the library (M2 2.1). */
    val ListView: ImageVector by lazy {
        fold("List") {
            ink("M9 6.5h11M9 12h11M9 17.5h11")
            spark("M4.8 6.5h0.01M4.8 12h0.01M4.8 17.5h0.01")
        }
    }

    /** The Tools stop on the dock (Milestone R, N2): a toolbox, so it never reads as Settings' sliders. */
    val Tools: ImageVector by lazy {
        fold("Tools") {
            ink("M4 9.5h16V19H4zM9 9.5V6.5a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v3")
            spark("M4 13.5h16M10.5 13.5v1.8h3v-1.8")
        }
    }

    /** Sort and filter: the library's sliders (M2 2.1). */
    val Sliders: ImageVector by lazy {
        fold("Sliders") {
            ink("M4 7h9.5M17.5 7H20M4 17h2.5M10.5 17H20")
            ink("M14 4.8v4.4M7 14.8v4.4")
        }
    }

    /** A paper plane: sending is the one thing OpenScanner does with a page that leaves the phone. */
    val Share: ImageVector by lazy {
        fold("Share") {
            group("plane") {
                ink("M20.5 3.5 3.5 10.2l6.8 2.9 2.9 6.8z")
                ink("m10.3 13.1 10.2-9.6")
                sparkFill("M20.5 3.5 10.3 13.1l2.9 6.8z")
            }
        }
    }

    val Download: ImageVector by lazy {
        fold("Download") {
            group("arrow") {
                ink("M12 4v11")
                ink("m7 10 5 5 5-5")
            }
            spark("M5 20h14")
        }
    }

    val Print: ImageVector by lazy {
        fold("Print") {
            ink("M7 9V4h10v5")
            ink("M5.5 9h13a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2z")
            group("sheet") { spark("M7 14h10v6H7z") }
        }
    }

    val Edit: ImageVector by lazy {
        fold("Edit") {
            group("pen", pivotX = 4f, pivotY = 20f) {
                ink("M4 20h4L19 9a2.8 2.8 0 0 0-4-4L4 16z")
                spark("m13.5 6.5 4 4")
            }
        }
    }

    /** A page with a T on it: the text the app read from a page. */
    val Text: ImageVector by lazy {
        fold("Text") {
            page()
            spark("M9 12h6M12 12v5")
        }
    }

    val Shield: ImageVector by lazy {
        fold("Shield") {
            ink("M12 3 5 6v6c0 4.2 3 7.6 7 9 4-1.4 7-4.8 7-9V6z")
            trimSpark("m9.2 12.2 2 2 3.8-4")
        }
    }

    val Language: ImageVector by lazy {
        fold("Language") {
            ink("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0 -17 0z")
            group("meridian", pivotX = 12f, pivotY = 12f) {
                ink("M3.5 12h17")
                ink("M12 3.5c2.5 2.6 3.6 5.4 3.6 8.5s-1.1 5.9-3.6 8.5c-2.5-2.6-3.6-5.4-3.6-8.5s1.1-5.9 3.6-8.5z")
            }
        }
    }

    val Undo: ImageVector by lazy {
        fold("Undo", mirror = true) {
            ink("M9 14 4 9l5-5")
            ink("M4 9h10a6 6 0 0 1 0 12h-3")
        }
    }

    val ChevronUp: ImageVector by lazy { fold("ChevronUp") { ink("m6 14.5 6-6 6 6") } }

    /** Left on the picture itself (a nudge), so it never mirrors; [Back] is the one that follows the layout direction. */
    val NudgeLeft: ImageVector by lazy { fold("NudgeLeft") { ink("m14.5 6-6 6 6 6") } }

    /** Right on the picture itself; see [NudgeLeft]. */
    val NudgeRight: ImageVector by lazy { fold("NudgeRight") { ink("m9.5 6 6 6-6 6") } }

    val ChevronDown: ImageVector by lazy { fold("ChevronDown") { ink("m6 9.5 6 6 6-6") } }

    val Remove: ImageVector by lazy { fold("Remove") { ink("M5 12h14") } }

    val Warning: ImageVector by lazy {
        fold("Warning") {
            ink("M10.3 4.9a2 2 0 0 1 3.4 0l7.4 12.7a2 2 0 0 1-1.7 3H4.6a2 2 0 0 1-1.7-3z")
            ink("M12 10v4")
            spark("M12 17.2v0.1")
        }
    }

    val Info: ImageVector by lazy {
        fold("Info") {
            ink("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0 -17 0z")
            ink("M12 11v5.5")
            spark("M12 7.8v0.1")
        }
    }

    // ---- The capture modes, for the orb's quick modes (idea board 10) and anywhere a mode is named.

    /** One page with its corner folded: a document. */
    val Page: ImageVector by lazy {
        fold("Page") {
            page()
            ink("M9 12.5h6M9 16h4")
        }
    }

    val Receipt: ImageVector by lazy {
        fold("Receipt") {
            ink("M6 3h12v18l-2-1.4-2 1.4-2-1.4-2 1.4-2-1.4L6 21z")
            ink("M9 8h6M9 11.5h6")
            spark("M9 15h3.5")
        }
    }

    val IdCard: ImageVector by lazy {
        fold("IdCard") {
            ink("M3.5 7a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z")
            ink("M7.5 11a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0z")
            ink("M6.3 15.5a3.2 3.2 0 0 1 6 0")
            spark("M14.5 10h3M14.5 13.5h3")
        }
    }

    val Book: ImageVector by lazy {
        fold("Book") {
            ink("M12 6.5C10 5 7 4.5 4 5v13c3-0.5 6 0 8 1.5 2-1.5 5-2 8-1.5V5c-3-0.5-6 0-8 1.5z")
            spark("M12 6.5v13")
        }
    }

    val Qr: ImageVector by lazy {
        fold("Qr") {
            ink("M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4z")
            spark("M14 14h2.5v2.5H14zM17.5 17.5H20V20h-2.5z")
        }
    }

    /** Several pages fanned: a pile scanned in one go. */
    val Pages: ImageVector by lazy {
        fold("Pages") {
            group("back") { ink("M8 4.5V4a1 1 0 0 1 1-1h7l4 4v11a1 1 0 0 1-1 1h-1") }
            group("front") {
                ink("M13 6.5H6a2 2 0 0 0-2 2V19a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V9.5z")
                ink("M13 6.5v2.2a0.8 0.8 0 0 0 0.8 0.8H16")
                sparkFill("M13 6.5v2.2a0.8 0.8 0 0 0 0.8 0.8H16z")
            }
        }
    }

    /** A document's contents: short lines set in from the margin, then the long ones, as a bookmark list (M3 3.1). */
    val Outline: ImageVector by lazy {
        fold("Outline") {
            ink("M4.5 7h2M4.5 12h2M4.5 17h2")
            ink("M9.5 7h10M11.5 12h8M11.5 17h8")
        }
    }

    // ---- One drawing per meaning (critique 2026-10-26): the paper plane, the pages and the pen each stood for four unrelated
    // things. These give the order, the post, the computer, the join, the signature, the picture, the table and the report their own.

    /** Up and down: the order a list is in, not a filter. */
    val Sort: ImageVector by lazy {
        fold("Sort") {
            ink("M8 19.5V4.5M4.5 8 8 4.5 11.5 8")
            spark("M16 4.5v15M12.5 16 16 19.5 19.5 16")
        }
    }

    /** An envelope: email. */
    val Mail: ImageVector by lazy {
        fold("Mail") {
            ink("M3.5 7a1.5 1.5 0 0 1 1.5-1.5h14A1.5 1.5 0 0 1 20.5 7v10a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 17z")
            spark("m4.5 7 7.5 6 7.5-6")
        }
    }

    /** A laptop: the computer a document is fetched from over Wi-Fi. */
    val Computer: ImageVector by lazy {
        fold("Computer") {
            ink("M5 6.5a1.5 1.5 0 0 1 1.5-1.5h11A1.5 1.5 0 0 1 19 6.5V15H5z")
            ink("M2.5 18.5h19")
            spark("M10 18.5h4")
        }
    }

    /** Two lines becoming one: documents joined. */
    val Merge: ImageVector by lazy {
        fold("Merge") {
            ink("M6.5 4v3.5a3 3 0 0 0 .9 2.1L12 14.2M17.5 4v3.5a3 3 0 0 1-.9 2.1L12 14.2V20")
            spark("m9 17 3 3 3-3")
        }
    }

    /** A signature on its line: fill and sign. */
    val Signature: ImageVector by lazy {
        fold("Signature") {
            ink("M3.5 16c1.8-2.8 3.4-7.5 5.2-7.5 1.9 0-.6 6.8 1.3 6.8 1.6 0 2.4-3.8 3.9-3.8 1.3 0 .8 2.8 2.3 2.8 1.2 0 2.3-1.2 4.3-1.3")
            spark("M3.5 19.5h17")
        }
    }

    /** A picture: a photo, a JPG, an image file. */
    val Image: ImageVector by lazy {
        fold("Image") {
            ink("M4 6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z")
            ink("m4.5 16.5 4.2-4.2 3.3 3.3 2.3-2.3 5.2 5.2")
            spark("M15.5 8.5h.01")
        }
    }

    /** Rows and columns: a table read from a page. */
    val Table: ImageVector by lazy {
        fold("Table") {
            ink("M4 5.5A1.5 1.5 0 0 1 5.5 4h13A1.5 1.5 0 0 1 20 5.5v13a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18.5z")
            ink("M4 14.5h16M10 9.5v10.5")
            spark("M4 9.5h16")
        }
    }

    /** Bars on a base line: a report of totals. */
    val Report: ImageVector by lazy {
        fold("Report") {
            ink("M4 20h16M7.5 16.5v-5M16.5 16.5v-3")
            spark("M12 16.5v-9")
        }
    }

    /**
     * All of the family, for the design gallery and the icon test. Every icon declared above belongs here: a glyph left out
     * is one the gallery and the test never see.
     */
    val all: List<ImageVector>
        get() = listOf(
            Page, Pages, Library, Scan, Search, Camera, Crop, Rotate, Share, Delete, Flash, Text, Receipt, IdCard, Book,
            Qr, Settings, Copy, Download, Print, Edit, Shield, Language, Undo, Add, Remove, Check, Close, Back,
            ChevronRight, ChevronUp, ChevronDown, NudgeLeft, NudgeRight, More, Warning, Info, Outline, Sort, Mail, Computer,
            Merge, Signature, Image, Table, Report, Folder, Tag, Pin, Grid, ListView, Tools, Sliders,
        )
}

/** Path names [OsIcon] recognises; see [OsIcons]. */
internal object FoldPart {
    const val INK = "ink"
    const val TRIM = "trim"
    const val SPARK = "spark"
    const val TRIM_SPARK = "trimSpark"
    const val SPARK_FILL = "sparkFill"
    const val KNOB = "knob"
    const val ROOT = "root"
}

/** Builds one Fold icon. Everything sits in a `root` group pivoted on the centre, which the generic motions move. */
private fun fold(name: String, mirror: Boolean = false, block: FoldBuilder.() -> Unit): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = mirror,
    )
    builder.addGroup(name = FoldPart.ROOT, pivotX = 12f, pivotY = 12f)
    FoldBuilder(builder).block()
    builder.clearGroup()
    return builder.build()
}

private class FoldBuilder(private val builder: ImageVector.Builder) {
    fun ink(d: String) = stroke(d, FoldPart.INK)

    fun trim(d: String) = stroke(d, FoldPart.TRIM)

    fun spark(d: String) = stroke(d, FoldPart.SPARK)

    fun trimSpark(d: String) = stroke(d, FoldPart.TRIM_SPARK)

    /** The family's signature: a page whose top-right corner is folded over, with the fold filled when active. */
    fun page() {
        ink("M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z")
        ink("M14 3v4a1 1 0 0 0 1 1h4")
        sparkFill("M14 3v4a1 1 0 0 0 1 1h4z")
    }

    fun sparkFill(d: String) {
        builder.addPath(
            pathData = addPathNodes(d),
            name = FoldPart.SPARK_FILL,
            fill = SolidColor(Color.Black),
            fillAlpha = 0f,
            stroke = null,
        )
    }

    fun knob(d: String) {
        builder.addPath(
            pathData = addPathNodes(d),
            name = FoldPart.KNOB,
            fill = SolidColor(Color.Black),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }

    fun group(name: String, pivotX: Float = 12f, pivotY: Float = 12f, block: FoldBuilder.() -> Unit) {
        builder.addGroup(name = name, pivotX = pivotX, pivotY = pivotY)
        block()
        builder.clearGroup()
    }

    private fun stroke(d: String, name: String) {
        builder.addPath(
            pathData = addPathNodes(d),
            name = name,
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
}

/** The family's stroke: a touch finer than the board's 1.8 so the folds read at 20dp. */
private const val STROKE = 1.75f
