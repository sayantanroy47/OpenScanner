// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.annotation

import kotlinx.serialization.Serializable

/**
 * The colours and stroke widths the person used last in annotate mode (M3 3.3, FR-ANN-005): kept per install, so the next
 * annotation starts where the last one stopped.
 *
 * Colours are `RRGGBB` hex strings and widths are points, so this schema has no dependency on the feature module that reads it.
 * A value a newer build wrote that this one cannot read is dropped by the reader, not by this schema.
 */
@Serializable
data class AnnotationStyleSettings(
    /** The most recent colour first, at most six. */
    val colors: List<String> = DEFAULT_COLORS,
    /** The most recent stroke width first, at most three. */
    val widths: List<Float> = DEFAULT_WIDTHS,
) {
    companion object {
        val DEFAULT_COLORS: List<String> = listOf("1C1A17", "FFD633", "D93029", "2168D3", "2E9A4F", "8C8C8C")
        val DEFAULT_WIDTHS: List<Float> = listOf(1.5f, 3f, 6f)

        val Default = AnnotationStyleSettings()
    }
}
