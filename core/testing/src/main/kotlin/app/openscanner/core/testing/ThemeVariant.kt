// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.designsystem.theme.GlassTier

/**
 * The dimensions a visual test is parameterised by (1.1-04, 1.1-11).
 *
 * The plan's definition of done asks every screen to be checked in both themes, all three glass
 * tiers, RTL and 200 % font. Those four axes multiply to 24 combinations, which no one writes by
 * hand per screen and no one keeps in step across screens. [all] is the single list every screenshot
 * test iterates, so adding an axis is one edit here rather than one per screen.
 *
 * The camera is always dark, so its tests use [darkOnly]: four combinations per tier rather than
 * eight, which is four fewer images that can never differ from another in the set.
 */
data class ThemeVariant(
    val dark: Boolean,
    val tier: GlassTier,
    val rtl: Boolean,
    val fontScale: Float,
) {
    /** A stable, file-name-safe id; the screenshot's name ends with this. */
    val id: String
        get() = buildString {
            append(if (dark) "dark" else "light")
            append('_').append(tier.name.lowercase())
            if (rtl) append("_rtl")
            if (fontScale > 1f) append("_font").append((fontScale * 100).toInt())
        }

    /**
     * The Robolectric qualifier string that puts the device in this variant.
     *
     * Layout direction comes first, then the night mode, and this order is measured rather than
     * assumed: Robolectric 4.17 accepts `ldrtl-night` and rejects `night-ldrtl` with "unrecognized
     * trailing qualifier segments". `RobolectricCanaryTest` asserts every variant in the matrix parses,
     * so a Robolectric upgrade that changes the grammar fails there rather than in a screenshot diff.
     */
    val qualifiers: String
        get() = buildString {
            append(if (rtl) "ldrtl" else "ldltr")
            append(if (dark) "-night" else "-notnight")
        }

    override fun toString(): String = id

    companion object {
        /** Every tier, in the order the design board lists them. */
        val TIERS: List<GlassTier> = GlassTier.entries.toList()

        /** 200 %, the accessibility floor NFR-A11Y-001 names. */
        const val LARGE_FONT_SCALE: Float = 2f

        /**
         * The full matrix: both themes × three tiers × LTR/RTL × 100 %/200 % font, with the large-font
         * pass taken on the light theme only. A 200 % font test doubles the count and the light theme
         * is the stricter one for text overflow, so the dark 200 % images would be duplicates.
         */
        val all: List<ThemeVariant> = buildList {
            for (dark in listOf(false, true)) {
                for (tier in TIERS) {
                    add(ThemeVariant(dark = dark, tier = tier, rtl = false, fontScale = 1f))
                    add(ThemeVariant(dark = dark, tier = tier, rtl = true, fontScale = 1f))
                }
            }
            for (tier in TIERS) {
                add(ThemeVariant(dark = false, tier = tier, rtl = false, fontScale = LARGE_FONT_SCALE))
                add(ThemeVariant(dark = false, tier = tier, rtl = true, fontScale = LARGE_FONT_SCALE))
            }
        }

        /** What a screen that is always dark is tested in (the camera, PRD §12). */
        val darkOnly: List<ThemeVariant> = all.filter { it.dark }

        /** One variant, for a test that is proving a specific case rather than covering a screen. */
        fun of(
            dark: Boolean = false,
            tier: GlassTier = GlassTier.FULL,
            rtl: Boolean = false,
            fontScale: Float = 1f,
        ): ThemeVariant = ThemeVariant(dark, tier, rtl, fontScale)
    }
}
