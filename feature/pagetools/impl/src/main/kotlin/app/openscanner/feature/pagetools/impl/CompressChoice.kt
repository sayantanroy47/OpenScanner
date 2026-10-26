// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.domain.pdf.CompressPreset
import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression

/**
 * How much detail a compressed copy keeps: the Quality segment on Make smaller (R.14a). Each step is one of the domain's named presets,
 * so its resolution and JPEG quality are the ones the presets define and the predictor already knows.
 */
enum class CompressQuality(val preset: CompressPreset) {
    BEST(CompressPreset.HIGH_QUALITY),
    BALANCED(CompressPreset.BALANCED),
    SMALLEST(CompressPreset.SMALLEST),
}

/** The tone a compressed copy is written in: the Colour segment on Make smaller (R.14a). */
enum class CompressColour(val mode: PdfColorMode) {
    IN_COLOUR(PdfColorMode.KEEP),
    GREY(PdfColorMode.GRAYSCALE),
    BLACK_AND_WHITE(PdfColorMode.BLACK_AND_WHITE),
}

/** One Quality and one Colour, as the setting the write and the predictor take. */
data class CompressChoice(val quality: CompressQuality, val colour: CompressColour) {
    /** The quality's resolution and JPEG quality, written in the chosen colour. */
    val setting: PdfCompression
        get() = quality.preset.setting.copy(colorMode = colour.mode)
}

/**
 * How the preview of a setting is drawn: the picture is scaled to the setting's share of the best quality's resolution, so a
 * lower resolution looks softer on the desk, and never below [MIN_SCALE], so the smallest setting still reads as a page.
 */
object CompressPreviewScale {
    /** The resolution the best quality is drawn at. */
    const val REFERENCE_DPI = 300

    /** The least a preview is scaled to. */
    const val MIN_SCALE = 0.2f

    /** The scale of [setting]'s preview, from [MIN_SCALE] to 1. */
    fun scaleFor(setting: PdfCompression): Float =
        (setting.maxDpi.toFloat() / REFERENCE_DPI).coerceIn(MIN_SCALE, 1f)
}
