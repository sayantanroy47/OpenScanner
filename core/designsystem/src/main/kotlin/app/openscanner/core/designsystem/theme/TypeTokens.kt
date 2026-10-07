// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

/**
 * Type tokens (ADR-0015).
 *
 * The design calls for Mona Sans as a bundled variable font: a wide cut for titles, tabular figures
 * for numbers. [fontFamily] is the hook where that font is installed — the app ships without the
 * binary until it is dropped into this module's `res/font`, because the font file is large and is
 * distributed under the OFL with its own licence notice. Until then the platform font is used and
 * every layout, size and weight below still applies.
 */
data class TypeTokens(
    val fontFamily: FontFamily = FontFamily.Default,
    /** The wide cut's `wdth` axis value; applied when a variable font is installed. */
    val titleWidthAxis: Float = 118f,
    val bodyWidthAxis: Float = 100f,
    /** Negative tracking on display sizes, per the design board. */
    val displayTrackingEm: Float = -0.02f,
    val titleTrackingEm: Float = -0.012f,
) {
    /** Material 3 typography with the family substituted in. */
    fun materialTypography(base: Typography = Typography()): Typography {
        fun TextStyle.withFamily() = copy(
            fontFamily = fontFamily,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
        )
        return Typography(
            displayLarge = base.displayLarge.withFamily().copy(letterSpacing = displayTrackingEm.sp),
            displayMedium = base.displayMedium.withFamily().copy(letterSpacing = displayTrackingEm.sp),
            displaySmall = base.displaySmall.withFamily().copy(letterSpacing = displayTrackingEm.sp),
            headlineLarge = base.headlineLarge.withFamily().copy(letterSpacing = titleTrackingEm.sp),
            headlineMedium = base.headlineMedium.withFamily().copy(letterSpacing = titleTrackingEm.sp),
            headlineSmall = base.headlineSmall.withFamily().copy(letterSpacing = titleTrackingEm.sp),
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
 * The app's type scale. Sizes come from the design board; the tracking and family come from the
 * tokens above so a theme can change them.
 */
object AppType {
    val pageCounter = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
    val sectionHeader = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.06.sp)
    val metadata = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal)
}
