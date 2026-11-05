// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which phones are Lite, and what that changes (M1 1.24-01, FR-UX-016). */
class DeviceTierTest {
    @Test
    fun a_phone_sold_with_three_gigabytes_is_lite_even_with_a_four_gigabyte_heap_class() {
        // A "3 GB" phone reports 2.7 to 3.1 GB; its heap class is the same as a 4 GB phone's.
        assertThat(DeviceTierDetector.decide(memoryClassMb = 256, totalRamMb = 2900)).isEqualTo(DeviceTier.T0_LITE)
        assertThat(DeviceTierDetector.decide(memoryClassMb = 256, totalRamMb = 3100)).isEqualTo(DeviceTier.T0_LITE)
        assertThat(DeviceTierDetector.decide(memoryClassMb = 192, totalRamMb = 2472)).isEqualTo(DeviceTier.T0_LITE)
    }

    @Test
    fun four_to_six_gigabyte_phones_are_standard_and_eight_and_more_are_flagships() {
        assertThat(DeviceTierDetector.decide(memoryClassMb = 256, totalRamMb = 3700)).isEqualTo(DeviceTier.T1_STANDARD)
        assertThat(DeviceTierDetector.decide(memoryClassMb = 384, totalRamMb = 5600)).isEqualTo(DeviceTier.T1_STANDARD)
        assertThat(DeviceTierDetector.decide(memoryClassMb = 512, totalRamMb = 7400)).isEqualTo(DeviceTier.T2_FLAGSHIP)
    }

    @Test
    fun the_lower_reading_wins_so_a_small_heap_on_a_big_phone_is_still_lite() {
        assertThat(DeviceTierDetector.decide(memoryClassMb = 128, totalRamMb = 8000)).isEqualTo(DeviceTier.T0_LITE)
        assertThat(DeviceTierDetector.decide(memoryClassMb = 512, totalRamMb = 3000)).isEqualTo(DeviceTier.T0_LITE)
    }

    @Test
    fun a_ram_figure_that_cannot_be_read_does_not_make_a_phone_lite() {
        assertThat(DeviceTierDetector.decide(memoryClassMb = 256, totalRamMb = 0)).isEqualTo(DeviceTier.T1_STANDARD)
    }

    @Test
    fun the_choice_in_settings_is_read_by_its_id_and_anything_else_is_automatic() {
        assertThat(TierChoice.fromId("lite").tier).isEqualTo(DeviceTier.T0_LITE)
        assertThat(TierChoice.fromId("standard").tier).isEqualTo(DeviceTier.T1_STANDARD)
        assertThat(TierChoice.fromId("full").tier).isEqualTo(DeviceTier.T2_FLAGSHIP)
        assertThat(TierChoice.fromId("auto").tier).isNull()
        assertThat(TierChoice.fromId("nonsense")).isEqualTo(TierChoice.AUTO)
        assertThat(TierChoice.fromId(null)).isEqualTo(TierChoice.AUTO)
    }

    @Test
    fun a_lite_phone_decodes_its_photographs_smaller_and_no_tier_decodes_less_than_the_lite_one() {
        val lite = TierPolicy.of(DeviceTier.T0_LITE)
        val standard = TierPolicy.of(DeviceTier.T1_STANDARD)
        val flagship = TierPolicy.of(DeviceTier.T2_FLAGSHIP)

        // A page at 300 dpi on A4 needs 3,508 px on the long side; the Lite phone keeps less than that to save its memory (S5-009).
        assertThat(lite.decodeLongEdgePx).isEqualTo(3000)
        assertThat(standard.decodeLongEdgePx).isEqualTo(3508)
        assertThat(flagship.decodeLongEdgePx).isAtLeast(standard.decodeLongEdgePx)
    }

    @Test
    fun a_lite_phone_does_less_at_once_and_looks_at_less_and_keeps_less_in_memory() {
        val lite = TierPolicy.of(DeviceTier.T0_LITE)
        val standard = TierPolicy.of(DeviceTier.T1_STANDARD)
        val flagship = TierPolicy.of(DeviceTier.T2_FLAGSHIP)

        assertThat(lite.workerParallelism).isEqualTo(1)
        assertThat(lite.workerParallelism).isLessThan(standard.workerParallelism)
        assertThat(standard.workerParallelism).isAtMost(flagship.workerParallelism)
        assertThat(lite.analysisIntervalMillis).isGreaterThan(standard.analysisIntervalMillis)
        // The detector is shown 1600 on every tier (A3-014, A3-009): at 1280 the Lite tier dropped a whole line of 8 pt print, so
        // no tier reads a smaller picture than another.
        assertThat(lite.textDetectionLongSide).isEqualTo(1600)
        assertThat(standard.textDetectionLongSide).isEqualTo(1600)
        assertThat(flagship.textDetectionLongSide).isEqualTo(standard.textDetectionLongSide)
        assertThat(lite.recognitionMaxEdgePx).isLessThan(standard.recognitionMaxEdgePx)
        assertThat(lite.recognitionBatchSize).isLessThan(standard.recognitionBatchSize)
        assertThat(lite.maxRenderPixels).isLessThan(standard.maxRenderPixels)
        assertThat(standard.maxRenderPixels).isAtMost(flagship.maxRenderPixels)
        // An A4 page at 300 dpi is 8.7 million pixels and fits every tier.
        assertThat(lite.maxRenderPixels).isAtLeast(2480L * 3508L)
        assertThat(lite.modelArena).isFalse()
        assertThat(standard.modelArena).isTrue()
        assertThat(lite.frostedGlassOnly).isTrue()
        assertThat(standard.frostedGlassOnly).isFalse()
        assertThat(DeviceTier.entries.map { TierPolicy.of(it).tier }).containsExactlyElementsIn(DeviceTier.entries)
    }
}
