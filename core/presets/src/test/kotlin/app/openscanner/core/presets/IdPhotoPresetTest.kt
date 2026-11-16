// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.presets

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IdPhotoPresetTest {
    /** A pack holding one valid preset; each test replaces one field of its text, so it changes one thing. */
    private fun pack(): String = """
        {"version":1,"presets":[{"id":"t","widthMm":35.0,"heightMm":45.0,"dpi":300,"widthPx":413,"heightPx":531,
        "headMinPercent":70,"headMaxPercent":80}]}
        """.trimIndent()

    @Test
    fun a_valid_preset_is_kept() {
        assertThat(IdPhotoPresets.parse(pack()).map { it.id }).containsExactly("t")
    }

    @Test
    fun a_head_taller_than_the_picture_is_dropped() {
        assertThat(IdPhotoPresets.parse(pack().replace("\"headMaxPercent\":80", "\"headMaxPercent\":150"))).isEmpty()
    }

    @Test
    fun a_preset_without_a_size_in_millimetres_or_a_resolution_is_dropped() {
        assertThat(IdPhotoPresets.parse(pack().replace("\"dpi\":300", "\"dpi\":0"))).isEmpty()
        assertThat(IdPhotoPresets.parse(pack().replace("\"widthMm\":35.0", "\"widthMm\":0.0"))).isEmpty()
    }

    @Test
    fun background_is_white_unless_it_is_six_hex_digits_after_a_hash() {
        assertThat(
            IdPhotoPreset(
                id = "a",
                widthMm = 1f,
                heightMm = 1f,
                widthPx = 1,
                heightPx = 1,
                headMinPercent = 1,
                headMaxPercent = 2,
                background = "#E6E6E6",
            ).backgroundRgb,
        ).isEqualTo(0xE6E6E6)
        assertThat(
            IdPhotoPreset(
                id = "a",
                widthMm = 1f,
                heightMm = 1f,
                widthPx = 1,
                heightPx = 1,
                headMinPercent = 1,
                headMaxPercent = 2,
                background = "#-12345",
            ).backgroundRgb,
        ).isEqualTo(0xFFFFFF)
        assertThat(
            IdPhotoPreset(
                id = "a",
                widthMm = 1f,
                heightMm = 1f,
                widthPx = 1,
                heightPx = 1,
                headMinPercent = 1,
                headMaxPercent = 2,
                background = "#FFF",
            ).backgroundRgb,
        ).isEqualTo(0xFFFFFF)
    }
}
