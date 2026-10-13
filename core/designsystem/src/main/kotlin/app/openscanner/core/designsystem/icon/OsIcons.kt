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
 * The board's icon set: bare line icons on a 24-unit grid, 1.8 stroke, round caps and joins (PRD §12: "bare line
 * icons, never boxed").
 *
 * Generated from the `P` table in `docs/design/prototype/generator/gen.js`, so an icon here is the artboard's icon
 * and not a look-alike; circles and rounded rectangles are written as the equivalent paths. Tint them like any
 * other `ImageVector` — the stroke colour is replaced by `Icon`'s tint.
 */
object OsIcons {
    val Search: ImageVector by lazy {
        lineIcon(
            "Search",
            "M4 11a7 7 0 1 0 14 0a7 7 0 1 0 -14 0z",
            "M20 20l-3.6-3.6",
        )
    }

    val Library: ImageVector by lazy {
        lineIcon(
            "Library",
            "M6 3.5h8a2 2 0 0 1 2 2v11a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-11a2 2 0 0 1 2 -2z",
            "M8 21h9a3 3 0 0 0 3-3V7",
        )
    }

    val Settings: ImageVector by lazy {
        lineIcon(
            "Settings",
            "M4 7h9M17 7h3M4 17h3M11 17h9",
            "M13 7a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z",
            "M7 17a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z",
        )
    }

    val Scan: ImageVector by lazy {
        lineIcon(
            "Scan",
            "M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2",
            "M8 12h8",
        )
    }

    val Flash: ImageVector by lazy {
        lineIcon(
            "Flash",
            "M13 3 5.5 13.5H11L10 21l7.5-10.5H12z",
        )
    }

    val Close: ImageVector by lazy {
        lineIcon(
            "Close",
            "M6 6l12 12M18 6 6 18",
        )
    }

    val ChevronRight: ImageVector by lazy {
        lineIcon(
            "ChevronRight",
            "m9.5 6 6 6-6 6",
        )
    }

    val Back: ImageVector by lazy {
        lineIcon(
            "Back",
            "m14.5 6-6 6 6 6",
        )
    }

    val Rotate: ImageVector by lazy {
        lineIcon(
            "Rotate",
            "M20 11a8 8 0 1 0-2.3 5.7",
            "M20 5v6h-6",
        )
    }

    val Crop: ImageVector by lazy {
        lineIcon(
            "Crop",
            "M6 2v14a2 2 0 0 0 2 2h14",
            "M18 22V8a2 2 0 0 0-2-2H2",
        )
    }

    val Camera: ImageVector by lazy {
        lineIcon(
            "Camera",
            "M4 8a2 2 0 0 1 2-2h2l1.5-2h5L16 6h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z",
            "M8.5 12.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z",
        )
    }

    val Delete: ImageVector by lazy {
        lineIcon(
            "Delete",
            "M4 7h16M10 11v6M14 11v6M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2l1-12M9 7V4h6v3",
        )
    }

    val Add: ImageVector by lazy {
        lineIcon(
            "Add",
            "M12 5v14M5 12h14",
        )
    }

    val Check: ImageVector by lazy {
        lineIcon(
            "Check",
            "m5 12.5 4.5 4.5L19 7.5",
        )
    }

    val Copy: ImageVector by lazy {
        lineIcon(
            "Copy",
            "M10 8h8a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2z",
            "M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2",
        )
    }

    val Share: ImageVector by lazy {
        lineIcon(
            "Share",
            "M15.5 5.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z",
            "M3.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z",
            "M15.5 18.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z",
            "m8.2 10.8 7.6-4.1M8.2 13.2l7.6 4.1",
        )
    }

    val Download: ImageVector by lazy {
        lineIcon(
            "Download",
            "M12 4v11",
            "m7 10 5 5 5-5",
            "M5 20h14",
        )
    }

    val Print: ImageVector by lazy {
        lineIcon(
            "Print",
            "M7 9V4h10v5",
            "M5.5 9h13a2 2 0 0 1 2 2v4a2 2 0 0 1 -2 2h-13a2 2 0 0 1 -2 -2v-4a2 2 0 0 1 2 -2z",
            "M7 14h10v6H7z",
        )
    }

    val Edit: ImageVector by lazy {
        lineIcon(
            "Edit",
            "M4 20h4L19 9a2.8 2.8 0 0 0-4-4L4 16z",
            "m13.5 6.5 4 4",
        )
    }

    val Text: ImageVector by lazy {
        lineIcon(
            "Text",
            "M5 6h14M12 6v13",
        )
    }

    val Shield: ImageVector by lazy {
        lineIcon(
            "Shield",
            "M12 3 5 6v6c0 4.2 3 7.6 7 9 4-1.4 7-4.8 7-9V6z",
        )
    }

    val Language: ImageVector by lazy {
        lineIcon(
            "Language",
            "M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0 -17 0z",
            "M3.5 12h17M12 3.5c2.5 2.6 3.6 5.4 3.6 8.5s-1.1 5.9-3.6 8.5c-2.5-2.6-3.6-5.4-3.6-8.5s1.1-5.9 3.6-8.5z",
        )
    }

    val Undo: ImageVector by lazy {
        lineIcon(
            "Undo",
            "M9 14 4 9l5-5",
            "M4 9h10a6 6 0 0 1 0 12h-3",
        )
    }

    // Not on the board's sheet; drawn in its hand (24 grid, 1.8 stroke, round caps) for the screens the board does not show.
    val ChevronUp: ImageVector by lazy { lineIcon("ChevronUp", "m6 14.5 6-6 6 6") }

    val ChevronDown: ImageVector by lazy { lineIcon("ChevronDown", "m6 9.5 6 6 6-6") }

    val Remove: ImageVector by lazy { lineIcon("Remove", "M5 12h14") }

    val Warning: ImageVector by lazy { lineIcon("Warning", "M12 4 2.8 19.5h18.4z", "M12 10v4.5", "M12 17.2v.1") }

    val Info: ImageVector by lazy {
        lineIcon("Info", "M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0 -17 0z", "M12 11v5.5", "M12 7.8v.1")
    }
}

private fun lineIcon(name: String, vararg paths: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
        .apply {
            paths.forEach { d ->
                addPath(
                    pathData = addPathNodes(d),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
        .build()
