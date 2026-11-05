// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LensChoiceTest {
    private val main = LensCandidate("0", minFocusDiopters = 10f, equivalentMm = 24f) // 10 cm
    private val ultraWide = LensCandidate("2", minFocusDiopters = 25f, equivalentMm = 13f) // 4 cm
    private val telephoto = LensCandidate("3", minFocusDiopters = 4f, equivalentMm = 70f) // 25 cm
    private val fixed = LensCandidate("4", minFocusDiopters = 0f, equivalentMm = 26f)

    @Test
    fun each_lens_is_named_by_its_kind_for_the_lens_row() {
        assertThat(LensOption("2", 13f, true).kind).isEqualTo(LensKind.ULTRA_WIDE)
        assertThat(LensOption("0", 24f, true).kind).isEqualTo(LensKind.MAIN)
        assertThat(LensOption("3", 70f, false).kind).isEqualTo(LensKind.TELEPHOTO)
        assertThat(LensOption("5", null, false).kind).isEqualTo(LensKind.UNKNOWN)
    }

    @Test
    fun the_closest_focusing_lens_wins() {
        assertThat(LensChoice.pick(listOf(telephoto, main))).isEqualTo("0")
    }

    @Test
    fun an_ultra_wide_is_not_chosen_for_its_close_focus_alone() {
        assertThat(LensChoice.pick(listOf(main, ultraWide, telephoto))).isEqualTo("0")
    }

    @Test
    fun an_ultra_wide_is_used_when_it_is_the_only_lens_that_can_focus() {
        assertThat(LensChoice.pick(listOf(ultraWide, fixed))).isEqualTo("2")
    }

    @Test
    fun a_fixed_focus_lens_is_never_picked_over_one_that_focuses() {
        assertThat(LensChoice.pick(listOf(fixed, telephoto))).isEqualTo("3")
    }

    @Test
    fun with_no_information_the_platform_default_stands() {
        assertThat(LensChoice.pick(listOf(fixed))).isNull()
        assertThat(LensChoice.pick(emptyList())).isNull()
    }

    @Test
    fun a_tie_goes_to_the_lens_nearest_the_main_focal_length() {
        val a = LensCandidate("a", 10f, equivalentMm = 24f)
        val b = LensCandidate("b", 10f, equivalentMm = 40f)
        assertThat(LensChoice.pick(listOf(b, a))).isEqualTo("a")
    }

    @Test
    fun the_switcher_lists_focusing_lenses_closest_first_and_marks_close_focus() {
        val options = LensChoice.options(listOf(telephoto, fixed, main, ultraWide))
        assertThat(options.map { it.id }).containsExactly("2", "0", "3").inOrder()
        assertThat(options.first { it.id == "2" }.closeFocus).isTrue()
        assertThat(options.first { it.id == "3" }.closeFocus).isFalse()
    }
}
