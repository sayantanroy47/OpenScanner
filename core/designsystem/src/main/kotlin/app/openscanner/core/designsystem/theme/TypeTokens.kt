// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.R

/** The bundled Mona Sans variable font, at its default width. */
private val monaSans: FontFamily = FontFamily(
    Font(R.font.mona_sans_variable, weight = FontWeight.Normal),
)

/**
 * Mona Sans with the wide cut applied.
 *
 * The variation settings are baked into the family, so a style that uses this one gets the wide cut without
 * naming an axis. See [TypeTokens.titleFamily].
 */
private val monaSansWide: FontFamily = FontFamily(
    Font(
        R.font.mona_sans_variable,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.width(120f)),
    ),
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
    val fontFamily: FontFamily = monaSans,
    /**
     * The wide cut's `wdth` axis value, for titles.
     *
     * 120 rather than 118: the design board's value, and inside Mona Sans's 75–125 range. It is a token
     * rather than a literal because a theme may want a narrower display face.
     */
    val titleWidthAxis: Float = 120f,
    val bodyWidthAxis: Float = 100f,
    /** Negative tracking on display sizes, per the design board. */
    val displayTrackingEm: Float = -0.02f,
    val titleTrackingEm: Float = -0.012f,
) {
    /**
     * The title family: Mona Sans with the wide cut applied.
     *
     * A value, not a function of the composition, because a `FontFamily` is immutable once built and the
     * axis is a token — a token does not change while a screen is on screen.
     */
    val titleFamily: FontFamily get() = monaSansWide

    /** Material 3 typography with the family substituted in, and the wide cut on the display roles. */
    fun materialTypography(base: Typography = Typography()): Typography {
        fun TextStyle.withFamily() = copy(
            fontFamily = fontFamily,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
        )

        fun TextStyle.withTitleWidth() = copy(fontFamily = titleFamily)

        return Typography(
            displayLarge = base.displayLarge.withFamily().withTitleWidth()
                .copy(letterSpacing = displayTrackingEm.sp),
            displayMedium = base.displayMedium.withFamily().withTitleWidth()
                .copy(letterSpacing = displayTrackingEm.sp),
            displaySmall = base.displaySmall.withFamily().withTitleWidth()
                .copy(letterSpacing = displayTrackingEm.sp),
            headlineLarge = base.headlineLarge.withFamily().withTitleWidth()
                .copy(letterSpacing = titleTrackingEm.sp),
            headlineMedium = base.headlineMedium.withFamily().withTitleWidth()
                .copy(letterSpacing = titleTrackingEm.sp),
            headlineSmall = base.headlineSmall.withFamily().withTitleWidth()
                .copy(letterSpacing = titleTrackingEm.sp),
            titleLarge = base.titleLarge.withFamily().copy(fontWeight = FontWeight.SemiBold),
            titleMedium = base.titleMedium.withFamily().copy(fontWeight = FontWeight.SemiBold),
            titleSmall = base.titleSmall.withFamily(),
            bodyLarge = base.bodyLarge.withFamily(),
            bodyMedium = base.bodyMedium.withFamily(),
            bodySmall = base.bodySmall.withFamily(),
            labelLarge = base.labelLarge.withFamily(),
            labelMedium = base.labelMedium.withFamily(),
            labelSmall = base.labelSmall.withFamily(),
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
    val pageCounter = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
    val sectionHeader = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.06.sp)
    val metadata = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal)

    /** Fixed-width text, for the diagnostics and crash reports: columns of numbers and stack frames line up (M1 1.25). */
    val mono = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, fontFamily = FontFamily.Monospace)
}
