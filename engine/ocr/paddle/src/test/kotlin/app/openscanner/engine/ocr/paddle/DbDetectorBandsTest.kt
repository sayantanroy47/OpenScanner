// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.TierPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** How the detector cuts a picture into bands (M1 1.24-02): the kept rows cover the map once, on the network's strides. */
class DbDetectorBandsTest {
    private fun assertCovers(bands: List<DbDetector.Band>, width: Int, height: Int, maxPixels: Long) {
        assertThat(bands.first().keepStart).isEqualTo(0)
        assertThat(bands.last().keepEnd).isEqualTo(height)
        bands.zipWithNext { a, b -> assertThat(b.keepStart).isEqualTo(a.keepEnd) }
        bands.forEach { band ->
            listOf(band.start, band.end, band.keepStart, band.keepEnd).forEach { assertThat(it % 32).isEqualTo(0) }
            assertThat(band.start).isAtMost(band.keepStart)
            assertThat(band.end).isAtLeast(band.keepEnd)
            assertThat(band.start).isAtLeast(0)
            assertThat(band.end).isAtMost(height)
            if (bands.size > 1) assertThat(width.toLong() * (band.end - band.start)).isAtMost(maxPixels)
        }
        // Each inner edge has the full overlap on both sides, so a line cut there lies whole in the neighbour's run.
        bands.zipWithNext { a, b ->
            assertThat(a.end - a.keepEnd).isEqualTo(DbDetector.BAND_OVERLAP)
            assertThat(b.keepStart - b.start).isEqualTo(DbDetector.BAND_OVERLAP)
        }
    }

    @Test
    fun a_picture_that_fits_is_one_band() {
        assertThat(DbDetector.bands(992, 1280, 1_270_000L)).containsExactly(DbDetector.Band(0, 1280, 0, 1280))
        assertThat(DbDetector.bands(1248, 1600, Long.MAX_VALUE)).hasSize(1)
    }

    @Test
    fun a_lite_page_at_1600_runs_in_three_bands_that_fit() {
        val limit = TierPolicy.of(DeviceTier.T0_LITE).textDetectionRunPixels
        // A letter page and an A4 page shrunk to a long side of 1600.
        for ((width, height) in listOf(1248 to 1600, 1120 to 1600)) {
            val bands = DbDetector.bands(width, height, limit)
            assertThat(bands).hasSize(3)
            assertCovers(bands, width, height, limit)
        }
    }

    @Test
    fun a_landscape_or_long_picture_takes_as_many_bands_as_it_needs() {
        val limit = TierPolicy.of(DeviceTier.T0_LITE).textDetectionRunPixels
        for ((width, height) in listOf(1600 to 1248, 640 to 1600, 1600 to 1600, 512 to 4096)) {
            assertCovers(DbDetector.bands(width, height, limit), width, height, limit)
        }
    }

    @Test
    fun the_other_tiers_run_a_page_whole() {
        assertThat(TierPolicy.of(DeviceTier.T1_STANDARD).textDetectionRunPixels).isEqualTo(Long.MAX_VALUE)
        assertThat(TierPolicy.of(DeviceTier.T2_FLAGSHIP).textDetectionRunPixels).isEqualTo(Long.MAX_VALUE)
    }
}
