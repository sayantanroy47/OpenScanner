// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.appearance

import kotlinx.serialization.Serializable

/**
 * Appearance settings (FR-UX-001, FR-UX-018).
 *
 * Values are stored as the ids the design system's enums publish, so this schema has no dependency
 * on the UI modules and a new theme family needs no change here (§3.4).
 */
@Serializable
data class AppearanceSettings(
    /** `system`, `dark` or `light`. */
    val themeMode: String = "system",
    /** The theme family id; `quiet_glass` is the only v1.0 family. */
    val themeFamily: String = "quiet_glass",
    /** `auto`, `full`, `reduced` or `frosted`; the resolver may still lower it (ADR-0011). */
    val glassTier: String = "auto",
    /** Reduce decorative motion even when the system setting is off (FR-UX-001). */
    val reduceMotion: Boolean = false,
    /** Haptics for capture, snap, drop, success and error (FR-UX-002). */
    val hapticsEnabled: Boolean = true,
) {
    companion object {
        val Default = AppearanceSettings()
    }
}
