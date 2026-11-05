// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.domain.pdf.workbench.BatesNumbering
import app.openscanner.core.domain.pdf.workbench.ExhibitNumbering
import app.openscanner.core.domain.pdf.workbench.ExhibitStamp
import app.openscanner.core.domain.pdf.workbench.StampTokens
import java.time.LocalDate

/**
 * The text the desk draws over the first page for a stamp form: what each line says, where it sits, and how the watermark is set. A
 * null line is not drawn.
 */
internal data class StampPreview(
    val header: String?,
    val footer: String?,
    val bates: String?,
    val exhibit: String?,
    val watermark: String?,
    /** The watermark's angle in degrees, as a PDF states it (anticlockwise). */
    val watermarkRotation: Float,
    /** The watermark's opacity, from zero to one. */
    val watermarkOpacity: Float,
)

/**
 * The stamps of [form] on page [page] (one-based) of a result with [pages] pages, expanded as the workbench writes them: {page},
 * {pages}, {title}, {bates} and {exhibit} take their values. A number the form does not read draws nothing, because the run refuses
 * such a form and writes nothing either.
 */
internal fun stampPreviewOf(
    form: StampForm,
    page: Int,
    pages: Int,
    title: String,
    /** The date the run writes for {date}: the day the result is made. */
    date: String = LocalDate.now().toString(),
): StampPreview {
    val index = (page - 1).coerceAtLeast(0)
    val bates = if (form.batesOn) batesLabel(form, index) else null
    val exhibit = if (form.exhibitOn) exhibitLabel(form, index) else null
    val values = buildMap {
        put("page", page.toString())
        put("pages", pages.toString())
        put("date", date)
        put("title", title)
        bates?.let { put("bates", it) }
        exhibit?.let { put("exhibit", it) }
    }
    return StampPreview(
        header = form.headerText.takeIf { it.isNotBlank() }?.let { StampTokens.expand(it, values) },
        footer = form.footerText.takeIf { it.isNotBlank() }?.let { StampTokens.expand(it, values) },
        bates = bates,
        exhibit = exhibit,
        // A watermark whose opacity or angle does not read is not drawn, because the run refuses such a form and writes nothing.
        watermark = form.watermarkText.takeIf {
            it.isNotBlank() && form.watermarkOpacity.toFloatOrNull() != null && form.watermarkAngle.toFloatOrNull() != null
        },
        watermarkRotation = form.watermarkAngle.toFloatOrNull() ?: DEFAULT_ANGLE,
        watermarkOpacity = ((form.watermarkOpacity.toFloatOrNull() ?: DEFAULT_OPACITY_PERCENT) / PERCENT).coerceIn(0f, 1f),
    )
}

/** The Bates number of the page at [index] (zero-based), or null when its start or digits do not read. */
private fun batesLabel(form: StampForm, index: Int): String? {
    val start = form.batesStart.toLongOrNull() ?: return null
    val digits = form.batesDigits.toIntOrNull() ?: return null
    return runCatching { BatesNumbering(form.batesPrefix, start, digits).format(index) }.getOrNull()
}

/** The exhibit label of the page at [index] (zero-based), letters or numbers as the form chooses. */
private fun exhibitLabel(form: StampForm, index: Int): String? {
    val numbering = if (form.exhibitNumbers) ExhibitNumbering.NUMBERS else ExhibitNumbering.LETTERS
    return runCatching { ExhibitStamp(form.exhibitPrefix, numbering).format(index) }.getOrNull()
}

private const val DEFAULT_ANGLE = 45f
private const val DEFAULT_OPACITY_PERCENT = 25f
private const val PERCENT = 100f
