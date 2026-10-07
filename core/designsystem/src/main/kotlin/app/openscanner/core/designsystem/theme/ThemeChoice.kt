// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

/**
 * The user's theme choice (FR-UX-001, FR-UX-018).
 *
 * The *choice* lives in the design system because the resolver needs it; the stored settings file
 * keeps it as its [id] string, so the settings schema does not depend on this module.
 */
enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
    ;

    val id: String
        get() = when (this) {
            SYSTEM -> "system"
            DARK -> "dark"
            LIGHT -> "light"
        }

    companion object {
        fun fromId(id: String?): ThemeMode = when (id) {
            "dark" -> DARK
            "light" -> LIGHT
            else -> SYSTEM
        }

        val ids: List<String> get() = listOf("system", "dark", "light")
    }
}

/**
 * The user's glass choice (FR-UX-018).
 *
 * `AUTO` lets the resolver decide from the API level, battery saver, reduced transparency and the
 * device tier (ADR-0011). A setting can lower the tier but never raise it above what the device
 * supports.
 */
enum class GlassTierPreference {
    AUTO,
    FULL,
    REDUCED,
    FROSTED,
    ;

    val id: String get() = name.lowercase()

    /** The tier this preference asks for, or null for `AUTO`. */
    val requestedTier: GlassTier?
        get() = when (this) {
            AUTO -> null
            FULL -> GlassTier.FULL
            REDUCED -> GlassTier.REDUCED
            FROSTED -> GlassTier.FROSTED
        }

    companion object {
        fun fromId(id: String?): GlassTierPreference = when (id) {
            "full" -> FULL
            "reduced" -> REDUCED
            "frosted" -> FROSTED
            else -> AUTO
        }

        val ids: List<String> get() = listOf("auto", "full", "reduced", "frosted")
    }
}
