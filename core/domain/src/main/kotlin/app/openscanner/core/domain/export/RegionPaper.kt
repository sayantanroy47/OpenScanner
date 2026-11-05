// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.PaperPreset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The paper a page with no paper of its own is printed on (A4-D1).
 *
 * A scan of a sheet is a picture of a known paper, so its PDF page is that paper: a page whose shape is within [SNAP_TOLERANCE] of
 * A4, Letter or Legal becomes that sheet, as a desk scanner's output does. A5 has A4's shape and cannot be told from it by shape
 * alone, so the A shape is A4, the size a document of that shape most often is. Any other shape (a receipt, a card, a whiteboard)
 * keeps its shape and is fitted inside the region's own paper, so it prints whole on the paper in the tray and never larger.
 */
object RegionPaper {
    /** How far a page's shape may be from a sheet's and still be that sheet: 3 %, more than a straightened page's error. */
    const val SNAP_TOLERANCE = 0.03f

    /** The sheets a page snaps to, by shape. */
    private val SNAPS = listOf(PaperPreset.A4, PaperPreset.LETTER, PaperPreset.LEGAL)

    /** The regions whose standard paper is US Letter (CLDR's paperSize data); the rest of the world uses A4. */
    private val LETTER_REGIONS = setOf("US", "CA", "MX", "PH", "BZ", "CL", "CO", "CR", "GT", "NI", "PA", "PR", "SV", "VE")

    /** The standard paper of [country], an ISO 3166 code as `Locale.getCountry` gives it. */
    fun forCountry(country: String): PaperPreset =
        if (country.uppercase(Locale.ROOT) in LETTER_REGIONS) PaperPreset.LETTER else PaperPreset.A4

    /** The standard paper where the phone is set to be. */
    fun default(): PaperPreset = forCountry(Locale.getDefault(Locale.Category.FORMAT).country)

    /** The sheet a page of [widthPx] by [heightPx] is, by its shape, or null when its shape is no standard sheet's. */
    fun snapped(widthPx: Int, heightPx: Int): PaperPreset? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val aspect = max(widthPx, heightPx).toFloat() / min(widthPx, heightPx)
        return SNAPS.firstOrNull { sheet -> abs(aspect / (sheet.heightMm / sheet.widthMm) - 1f) <= SNAP_TOLERANCE }
    }

    /**
     * The size, in millimetres and in the page's own orientation, of a page of [widthPx] by [heightPx] that names no paper: the sheet
     * its shape is, or its own shape fitted inside [regionPaper] turned the same way.
     */
    fun sizeMm(widthPx: Int, heightPx: Int, regionPaper: PaperPreset): Pair<Float, Float> {
        val portrait = heightPx >= widthPx
        val sheet = snapped(widthPx, heightPx)
        if (sheet != null || widthPx <= 0 || heightPx <= 0) {
            val paper = sheet ?: regionPaper
            return if (portrait) paper.widthMm to paper.heightMm else paper.heightMm to paper.widthMm
        }
        val longPx = max(widthPx, heightPx).toFloat()
        val shortPx = min(widthPx, heightPx).toFloat()
        val mmPerPx = min(regionPaper.heightMm / longPx, regionPaper.widthMm / shortPx)
        return widthPx * mmPerPx to heightPx * mmPerPx
    }
}
