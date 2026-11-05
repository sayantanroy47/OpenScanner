// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.R

/** A word the reader was not sure of, marked inside text that can still be edited: slanted and underlined, so colour is not the only sign. */
val UnsureWordStyle: SpanStyle = SpanStyle(fontStyle = FontStyle.Italic, textDecoration = TextDecoration.Underline)

/** Mona Sans's widest instance: the top of its 75–125 `wdth` range. */
private const val HERO_WIDTH_AXIS = 125f

/** The weights the design uses. Each is a real instance on the variable font's `wght` axis. */
private val designWeights = listOf(400, 500, 600, 700, 800)

/**
 * Mona Sans at one `wdth`, with **every weight declared explicitly** on the `wght` axis.
 *
 * Declaring only `FontWeight.Normal` (as the first build did) left Android to draw every other weight from the
 * file's default instance — titles came out hairline-thin and bold text was synthetic. A variable font has to be
 * told which instance each `FontWeight` is.
 */
private fun monaSans(widthAxis: Float): FontFamily = FontFamily(
    designWeights.map { w ->
        Font(
            R.font.mona_sans_variable,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(
                FontVariation.weight(w),
                FontVariation.width(widthAxis),
            ),
        )
    },
)

/**
 * Type tokens (ADR-0015, M1 task 1.2-01).
 *
 * ## The bundled font, and why it is the three-axis build
 *
 * **Mona Sans ships as a variable font**, so all three of the design's typographic ideas are one file: a
 * **wide cut for titles** (`wdth` at [titleWidthAxis], applied to the display and headline roles through
 * [titleFamily]), **normal width for interface text**, and **tabular figures for numbers** (see [tabular]).
 *
 * `res/font/mona_sans_variable.ttf` is Mona Sans v2.0.27's `MonaSansVF[wdth,opsz,wght].ttf` —
 * **756 KB, and the only published build that carries a `wdth` axis at all.** The two-axis
 * `MonaSansVF[opsz,wght].ttf` is 340 KB and has no width axis, so "a wide cut for titles" is not
 * expressible with it; the dedicated `-Expanded` static file is 522 KB and loses weight interpolation. The
 * axes were **read out of the `fvar` table rather than assumed**: `wdth` 75–125 (default 100),
 * `wght` 200–900, `opsz` 0–100 — so the plan's `wdth ≈ 120` sits inside the range. 756 KB is counted
 * against the size budget, on a release that already carries MuPDF, OpenCV and ONNX Runtime.
 *
 * ## Licensing, which is the part no build gate can see
 *
 * OFL-1.1 requires the notice to travel with the font. `third_party/mona-sans/OFL.txt` is the vendored text
 * and `tools/licenses/vendored.json` lists it, so the Licences screen renders it — the same arrangement
 * libjpeg-turbo needed, and for the same reason: `licensee` reads the Gradle dependency graph, and a font
 * file is in no graph.
 */
data class TypeTokens(
    /**
     * The wide cut's `wdth` axis value, for titles: the board's `font-stretch: 118%`, inside Mona Sans's 75–125
     * range. A token rather than a literal because a theme may want a narrower display face.
     */
    val titleWidthAxis: Float = 118f,
    val bodyWidthAxis: Float = 100f,
    /** The board tracks every title at -0.02em (an em value, not sp: it scales with the size). */
    val titleTrackingEm: Float = -0.02f,
) {
    /** Interface text: Mona Sans at normal width. */
    val fontFamily: FontFamily = monaSans(bodyWidthAxis)

    /** Titles: Mona Sans with the wide cut applied. */
    val titleFamily: FontFamily = monaSans(titleWidthAxis)

    /** The widest cut the font has, for the big screen titles that collapse as you scroll (idea board 15). */
    val heroFamily: FontFamily = monaSans(HERO_WIDTH_AXIS)

    /** A top-level screen's big title: the widest cut, extra bold, tight. */
    val hero: TextStyle = TextStyle(
        fontFamily = heroFamily,
        fontSize = 42.sp,
        lineHeight = 46.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.03f).em,
    )

    /** A group heading in a list (Today, This week, September): the wide cut at a reading size. */
    val group: TextStyle = TextStyle(
        fontFamily = titleFamily,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = titleTrackingEm.em,
    )

    /**
     * Material 3 typography on the board's scale (`docs/design/prototype/generator/gen.js`).
     *
     * | Role | Board use | Size / line | Weight |
     * |---|---|---|---|
     * | displaySmall | screen title (Library, Settings) | 36 / 40 | 700 wide |
     * | headlineMedium | document title | 28 / 32 | 700 wide |
     * | headlineSmall | sheet title (Share) | 24 / 28 | 700 wide |
     * | titleLarge | tool-bar title (Review), size estimate | 22 / 26 | 700 wide |
     * | titleMedium | card and row titles | 15 / 19 | 600 |
     * | titleSmall | secondary buttons, tool labels | 14 / 18 | 600 |
     * | bodyLarge | inputs, search field | 16 / 22 | 400 |
     * | bodyMedium | prose (page text, explainers) | 14.5 / 22 | 400 |
     * | bodySmall | metadata lines | 12.5 / 17 | 400 |
     * | labelLarge | primary action | 15.5 / 20 | 700 |
     * | labelMedium | chips, section headers | 13.5 / 18 | 600 |
     * | labelSmall | labels under icons (dock, tool bars) | 11 / 14 | 600 |
     */
    fun materialTypography(): Typography {
        val align = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None,
        )

        fun body(size: Float, line: Float, weight: Int) = TextStyle(
            fontFamily = fontFamily,
            fontSize = size.sp,
            lineHeight = line.sp,
            fontWeight = FontWeight(weight),
            lineHeightStyle = align,
        )

        fun title(size: Float, line: Float) = TextStyle(
            fontFamily = titleFamily,
            fontSize = size.sp,
            lineHeight = line.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = titleTrackingEm.em,
            lineHeightStyle = align,
        )

        return Typography(
            displayLarge = title(44f, 48f),
            displayMedium = title(40f, 44f),
            displaySmall = title(36f, 40f),
            headlineLarge = title(32f, 36f),
            headlineMedium = title(28f, 32f),
            headlineSmall = title(24f, 28f),
            titleLarge = title(22f, 26f),
            titleMedium = body(15f, 19f, 600),
            titleSmall = body(14f, 18f, 600),
            bodyLarge = body(16f, 22f, 400),
            bodyMedium = body(14.5f, 22f, 400),
            bodySmall = body(12.5f, 17f, 400),
            labelLarge = body(15.5f, 20f, 700),
            labelMedium = body(13.5f, 18f, 600),
            labelSmall = body(11f, 14f, 600),
        )
    }
}

/**
 * Tabular figures, for numbers that sit in a column.
 *
 * `tnum` gives every digit the same width, which is what stops a column of file sizes from shimmering as
 * the figures change and what lets two numbers be compared by eye down a column. It is applied **by the
 * call site rather than to all type**: prose reads worse in tabular figures, and a lone page counter gains
 * nothing. The scan list's metadata, the size estimate and the trash's day counts are where it earns its
 * keep.
 *
 * A `TextStyle` extension rather than a family, because `tnum` is an OpenType *feature* and not an axis —
 * the family already carries the glyphs.
 */
fun TextStyle.tabular(): TextStyle = copy(
    fontFeatureSettings = listOf("tnum").joinToString(", "),
)

/**
 * The app's type scale.
 *
 * Sizes come from the design board; the tracking and the family come from [TypeTokens] above, so a theme can
 * change them. These are the styles that sit *outside* Material 3's fifteen roles — a section header and a
 * metadata line are not `labelSmall` and `bodySmall` with different numbers, they are their own steps on the
 * board.
 */
object AppType {
    /**
     * Mona Sans for these steps too. A `TextStyle` with no family replaces the theme's style wholesale, so without it
     * every section heading and metadata line fell back to the system face beside Mona Sans titles.
     */
    private val family: FontFamily = TypeTokens().fontFamily

    val pageCounter = TextStyle(fontFamily = family, fontSize = 13.sp, fontWeight = FontWeight.Medium)

    /** The board's group heading: 13px, 600, sentence case, faint ink — no capitals, no tracking. */
    val sectionHeader =
        TextStyle(fontFamily = family, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val metadata =
        TextStyle(fontFamily = family, fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal)

    /** The viewer's sheet titles (outline, inspector, reading options): 17, 600. */
    val sheetTitle = TextStyle(fontFamily = family, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

    /** The prose in the viewer's sheets: 15, 400. */
    val sheetBody = TextStyle(fontFamily = family, fontSize = 15.sp, fontWeight = FontWeight.Normal)

    /** A one-time code read across a room, such as the Wi-Fi transfer PIN (M7 7.4): 45, 600, tabular, spaced. */
    val code = TextStyle(fontFamily = family, fontSize = 45.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 4.sp)
        .tabular()

    /** Fixed-width text, for the diagnostics and crash reports: columns of numbers and stack frames line up (M1 1.25). */
    val mono = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, fontFamily = FontFamily.Monospace)
}
