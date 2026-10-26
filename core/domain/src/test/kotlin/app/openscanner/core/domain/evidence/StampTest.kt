// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.evidence

import app.openscanner.core.domain.ops.OpContext
import app.openscanner.core.domain.ops.OpParameters
import app.openscanner.core.domain.ops.StampOp
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant

/** The visible stamp: its text, and what drawing it does to a page (M1 1.23-02). */
class StampTest {
    private fun stamp(image: PixelImage, text: String): PixelImage {
        val op = StampOp()
        return op.apply(image, OpParameters(op.schema.normalise(mapOf("text" to text))), OpContext(false))
    }

    private val utc = java.time.ZoneOffset.UTC

    private fun page() = PixelImage.filled(640, 480, 240, 240, 240)

    @Test
    fun the_text_is_the_time_in_utc_and_the_place_when_it_is_known() {
        val now = Instant.parse("2026-10-09T09:41:07Z")
        val place = EvidenceManifest.LocationInfo(51.5007, -0.1246, 12f, "2026-10-09T09:41:05Z")

        assertThat(EvidenceStamp.text(now, null, utc)).isEqualTo("2026-10-09 09:41:07 UTC")
        assertThat(EvidenceStamp.text(now, place, utc)).isEqualTo("2026-10-09 09:41:07 UTC 51.5007 N 0.1246 W")
        assertThat(EvidenceStamp.text(now, place.copy(latitude = -33.8688, longitude = 151.2093), utc))
            .isEqualTo("2026-10-09 09:41:07 UTC 33.8688 S 151.2093 E")
    }

    @Test
    fun the_text_only_uses_characters_the_stamps_font_can_draw() {
        val now = Instant.parse("2026-10-09T09:41:07Z")
        val place = EvidenceManifest.LocationInfo(-33.8688, 151.2093, 12f, "2026-10-09T09:41:05Z")

        val paris = java.time.ZoneId.of("Europe/Paris")
        val text = EvidenceStamp.text(now, place, paris)

        assertThat(text).isEqualTo("2026-10-09 09:41:07 UTC (11:41 +02:00) 33.8688 S 151.2093 E")
        assertThat(text.all { it in app.openscanner.core.domain.ops.StampFont.KNOWN }).isTrue()
    }

    @Test
    fun a_stamp_from_a_phone_outside_utc_is_kept_by_the_schema_and_drawn() {
        // The brackets and the plus sign of the local time must survive the recipe's schema, or the band is silently not drawn.
        val now = Instant.parse("2026-10-21T15:38:05Z")
        val place = EvidenceManifest.LocationInfo(12.9716, 77.5946, 12f, "2026-10-21T15:38:03Z")
        val text = EvidenceStamp.text(now, place, java.time.ZoneId.of("Asia/Kolkata"))
        assertThat(text).isEqualTo("2026-10-21 15:38:05 UTC (21:08 +05:30) 12.9716 N 77.5946 E")

        val op = StampOp()
        val normalised = op.schema.normalise(mapOf("text" to text))

        assertThat(normalised["text"]).isEqualTo(text)
        val source = page()
        val stamped = stamp(source, text)
        assertThat(stamped.rgb.contentEquals(source.rgb)).isFalse()
        assertThat(stamped.red(2, 470)).isEqualTo(60)
    }

    @Test
    fun every_character_the_stamp_font_knows_passes_the_schema() {
        val op = StampOp()
        val all = app.openscanner.core.domain.ops.StampFont.KNOWN
        assertThat(op.schema.normalise(mapOf("text" to all))["text"]).isEqualTo(all)
    }

    @Test
    fun the_stamp_darkens_a_band_along_the_bottom_left_and_writes_in_white_and_leaves_the_rest_alone() {
        val source = page()

        val stamped = stamp(source, "2026-10-09 09:41:07 UTC")

        // The band: the page's own pixels are dimmed under it, and the letters are white on top.
        assertThat(stamped.red(2, 470)).isEqualTo(60)
        var white = 0
        for (y in 440 until 480) for (x in 0 until 320) if (stamped.red(x, y) == 255) white++
        assertThat(white).isGreaterThan(100)
        // Everywhere else is the page as it was, and the input was not touched.
        assertThat(stamped.red(400, 100)).isEqualTo(240)
        assertThat(stamped.red(639, 479)).isEqualTo(240)
        assertThat(source.red(2, 470)).isEqualTo(240)
    }

    @Test
    fun a_line_that_has_nothing_the_font_knows_changes_nothing() {
        val source = page()

        val result = stamp(source, "abc")

        assertThat(result.rgb.contentEquals(source.rgb)).isTrue()
    }
}
