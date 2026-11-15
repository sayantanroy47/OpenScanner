// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FilterPlanTest {
    private fun plan(id: String, adjust: Adjustments = Adjustments(), oneBit: Boolean = false) =
        FilterPlan.of(FilterRef(id = id, oneBit = oneBit), adjust)

    @Test
    fun original_and_an_unresolved_auto_leave_the_pixels_alone() {
        assertThat(plan(FilterIds.ORIGINAL)).isEmpty()
        assertThat(plan(FilterIds.AUTO)).isEmpty()
    }

    @Test
    fun every_other_filter_does_something_and_a_black_and_white_one_ends_in_a_threshold() {
        listOf(
            FilterIds.MAGIC_COLOR, FilterIds.GRAYSCALE, FilterIds.BLACK_AND_WHITE, FilterIds.LIGHTEN,
            FilterIds.ECO, FilterIds.WHITEBOARD, FilterIds.RECEIPT, FilterIds.ID_CARD,
        ).forEach { id -> assertThat(plan(id)).isNotEmpty() }
        assertThat(plan(FilterIds.BLACK_AND_WHITE).last()).isEqualTo(FilterOp.Binarize)
    }

    @Test
    fun the_order_is_cast_then_light_then_levels_then_colour_then_sharpness_then_threshold() {
        val ops = plan(FilterIds.WHITEBOARD)
        val order = listOf(
            FilterOp.WhiteBalance::class, FilterOp.Shadows::class, FilterOp.Whiten::class,
            FilterOp.Saturate::class, FilterOp.Unsharp::class,
        )
        assertThat(ops.map { it::class }).containsExactlyElementsIn(order).inOrder()
    }

    @Test
    fun sharpening_never_runs_before_the_cast_and_the_shadows_are_gone() {
        val ops = plan(FilterIds.MAGIC_COLOR, Adjustments(detail = 1f))
        val sharpen = ops.indexOfFirst { it is FilterOp.Unsharp }
        val shadows = ops.indexOfFirst { it is FilterOp.Shadows }
        val balance = ops.indexOfFirst { it is FilterOp.WhiteBalance }
        assertThat(sharpen).isGreaterThan(shadows)
        assertThat(sharpen).isGreaterThan(balance)
    }

    @Test
    fun the_sliders_switch_steps_on_that_the_filter_did_not_include() {
        val ops = plan(
            FilterIds.GRAYSCALE,
            Adjustments(shadowRemoval = true, paperWhitening = true, whiteBalance = true, detail = 0.5f),
        )
        assertThat(ops.filterIsInstance<FilterOp.Shadows>()).hasSize(1)
        assertThat(ops.filterIsInstance<FilterOp.Whiten>()).hasSize(1)
        assertThat(ops.filterIsInstance<FilterOp.WhiteBalance>()).hasSize(1)
        assertThat(ops.filterIsInstance<FilterOp.Unsharp>().single().amount).isWithin(1e-5f).of(0.6f)
    }

    @Test
    fun a_slider_does_not_double_a_step_the_filter_already_has() {
        val ops = plan(FilterIds.WHITEBOARD, Adjustments(shadowRemoval = true))
        assertThat(ops.filterIsInstance<FilterOp.Shadows>()).hasSize(1)
    }

    @Test
    fun the_one_bit_variant_adds_a_threshold_to_any_filter() {
        assertThat(plan(FilterIds.RECEIPT, oneBit = true).last()).isEqualTo(FilterOp.Binarize)
        assertThat(plan(FilterIds.ORIGINAL, oneBit = true)).containsExactly(FilterOp.Gray, FilterOp.Binarize).inOrder()
    }

    @Test
    fun the_paper_looks_take_the_shadow_model_and_black_and_white_does_not() {
        // S6-D01 (SH1): Magic Color and Lighten divide out the model's lighting first; R4 F1-D01 adds Whiteboard and Receipt
        // (Jung real shadows: delta-E in the shadow 7.72 -> 6.62 and 5.72 -> 5.41). B&W, and a shadow step switched on from the
        // sliders, keep the classic pass alone.
        assertThat(plan(FilterIds.MAGIC_COLOR).filterIsInstance<FilterOp.Shadows>().single())
            .isEqualTo(FilterOp.Shadows(1f, learned = true))
        assertThat(plan(FilterIds.LIGHTEN).filterIsInstance<FilterOp.Shadows>().single())
            .isEqualTo(FilterOp.Shadows(0.7f, learned = true))
        listOf(FilterIds.WHITEBOARD, FilterIds.RECEIPT).forEach { id ->
            assertThat(plan(id).filterIsInstance<FilterOp.Shadows>().single()).isEqualTo(FilterOp.Shadows(1f, learned = true))
        }
        assertThat(plan(FilterIds.BLACK_AND_WHITE).filterIsInstance<FilterOp.Shadows>().single().learned).isFalse()
        val fromSlider = plan(FilterIds.GRAYSCALE, Adjustments(shadowRemoval = true)).filterIsInstance<FilterOp.Shadows>().single()
        assertThat(fromSlider.learned).isFalse()
    }

    @Test
    fun brightness_and_contrast_are_a_linear_pass_that_a_threshold_makes_pointless() {
        val adjust = Adjustments(brightness = 0.2f)
        assertThat(FilterPlan.needsLinear(adjust, plan(FilterIds.MAGIC_COLOR))).isTrue()
        assertThat(FilterPlan.needsLinear(adjust, plan(FilterIds.BLACK_AND_WHITE))).isFalse()
        assertThat(FilterPlan.needsLinear(Adjustments(), plan(FilterIds.MAGIC_COLOR))).isFalse()
    }
}
