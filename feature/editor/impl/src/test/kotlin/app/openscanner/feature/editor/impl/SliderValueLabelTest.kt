// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The Adjust sheet's slider values read the same way on every slider (R.fixA1): the neutral value is "0" on brightness and
 * contrast (two-way, the thumb in the middle) and on detail (one-way, the thumb at the start).
 */
class SliderValueLabelTest {
    @Test
    fun the_neutral_value_reads_zero_on_a_two_way_and_a_one_way_slider() {
        assertThat(sliderValueLabel(0f, bipolar = true)).isEqualTo("0")
        assertThat(sliderValueLabel(0f, bipolar = false)).isEqualTo("0")
    }

    @Test
    fun a_value_that_rounds_to_nothing_reads_zero_without_a_sign() {
        assertThat(sliderValueLabel(0.04f, bipolar = true)).isEqualTo("0")
        assertThat(sliderValueLabel(-0.04f, bipolar = true)).isEqualTo("0")
        assertThat(sliderValueLabel(0.04f, bipolar = false)).isEqualTo("0")
    }

    @Test
    fun a_two_way_slider_says_which_way_and_a_one_way_slider_how_much() {
        assertThat(sliderValueLabel(0.3f, bipolar = true)).isEqualTo("+0.3")
        assertThat(sliderValueLabel(-0.3f, bipolar = true)).isEqualTo("-0.3")
        assertThat(sliderValueLabel(0.3f, bipolar = false)).isEqualTo("0.3")
        assertThat(sliderValueLabel(0.96f, bipolar = false)).isEqualTo("1.0")
    }
}
