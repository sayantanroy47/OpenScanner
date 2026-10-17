// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlacementGeometryTest {
    private val pageWidth = 600f
    private val pageHeight = 800f

    private fun placement(
        centreX: Float = 300f,
        centreY: Float = 400f,
        width: Float = 100f,
        height: Float = 50f,
        rotation: Float = 0f,
    ) = SignaturePlacement(
        id = "p1",
        pageIndex = 0,
        centreXPt = centreX,
        centreYPt = centreY,
        widthPt = width,
        heightPt = height,
        rotationDegrees = rotation,
        assetId = "asset",
    )

    @Test
    fun a_new_placement_sits_in_the_lower_part_of_the_page_with_the_picture_shape() {
        val p = PlacementGeometry.newPlacement("n", 2, "a", aspect = 2f, pageWidthPt = pageWidth, pageHeightPt = pageHeight)
        assertThat(p.pageIndex).isEqualTo(2)
        assertThat(p.widthPt / p.heightPt).isWithin(0.01f).of(2f)
        assertThat(p.centreYPt).isGreaterThan(pageHeight * 0.6f)
        assertThat(p.leftPt).isAtLeast(0f)
        assertThat(p.rightPt).isAtMost(pageWidth)
        assertThat(p.bottomPt).isAtMost(pageHeight)
    }

    @Test
    fun a_new_placement_is_capped_on_a_wide_page() {
        val p = PlacementGeometry.newPlacement("n", 0, "a", aspect = 3f, pageWidthPt = 5000f, pageHeightPt = 6000f)
        assertThat(p.widthPt).isAtMost(200f)
    }

    @Test
    fun moving_keeps_the_centre_on_the_page() {
        val far = PlacementGeometry.moved(placement(), dxPt = 10_000f, dyPt = -10_000f, pageWidthPt, pageHeightPt)
        assertThat(far.centreXPt).isWithin(0.001f).of(pageWidth - 50f)
        assertThat(far.centreYPt).isWithin(0.001f).of(25f)
    }

    @Test
    fun moving_by_a_small_amount_moves_exactly_that_much() {
        val moved = PlacementGeometry.moved(placement(), dxPt = 12.5f, dyPt = -7f, pageWidthPt, pageHeightPt)
        assertThat(moved.centreXPt).isWithin(0.001f).of(312.5f)
        assertThat(moved.centreYPt).isWithin(0.001f).of(393f)
    }

    @Test
    fun scaling_keeps_the_proportions() {
        val bigger = PlacementGeometry.scaled(placement(), 2f, pageWidth, pageHeight)
        assertThat(bigger.widthPt).isWithin(0.001f).of(200f)
        assertThat(bigger.heightPt).isWithin(0.001f).of(100f)
    }

    @Test
    fun scaling_a_tall_signature_keeps_its_height_as_the_long_side() {
        val tall = placement(width = 40f, height = 80f)
        val smaller = PlacementGeometry.scaled(tall, 0.5f, pageWidth, pageHeight)
        assertThat(smaller.heightPt).isWithin(0.001f).of(40f)
        assertThat(smaller.widthPt).isWithin(0.001f).of(20f)
    }

    @Test
    fun scaling_never_goes_below_the_minimum_or_past_the_page() {
        val tiny = PlacementGeometry.scaled(placement(), 0.001f, pageWidth, pageHeight)
        assertThat(tiny.widthPt).isWithin(0.001f).of(PlacementGeometry.MIN_SIZE_PT)
        val huge = PlacementGeometry.scaled(placement(), 100f, pageWidth, pageHeight)
        assertThat(huge.widthPt).isAtMost(pageWidth)
        assertThat(huge.heightPt).isAtMost(pageHeight)
    }

    @Test
    fun rotation_is_normalised_to_minus_180_to_180() {
        assertThat(PlacementGeometry.rotated(placement(), 370f).rotationDegrees).isWithin(0.001f).of(10f)
        assertThat(PlacementGeometry.rotated(placement(), -190f).rotationDegrees).isWithin(0.001f).of(170f)
        assertThat(PlacementGeometry.rotated(placement(), 180f).rotationDegrees).isWithin(0.001f).of(180f)
        assertThat(PlacementGeometry.rotated(placement(), -180f).rotationDegrees).isWithin(0.001f).of(180f)
        assertThat(PlacementGeometry.rotated(placement(), 90f).rotationDegrees).isWithin(0.001f).of(90f)
    }

    @Test
    fun unrotated_corners_are_the_rectangle_corners_in_screen_order() {
        val corners = PlacementGeometry.corners(placement())
        assertThat(corners[0].first).isWithin(0.001f).of(250f)
        assertThat(corners[0].second).isWithin(0.001f).of(375f)
        assertThat(corners[2].first).isWithin(0.001f).of(350f)
        assertThat(corners[2].second).isWithin(0.001f).of(425f)
    }

    @Test
    fun a_quarter_turn_clockwise_moves_the_top_left_corner_to_the_top_right() {
        val corners = PlacementGeometry.corners(placement(rotation = 90f))
        // Centre (300, 400); the top-left corner (250, 375) lands at (325, 350): above and to the right of the centre.
        assertThat(corners[0].first).isWithin(0.01f).of(325f)
        assertThat(corners[0].second).isWithin(0.01f).of(350f)
    }

    @Test
    fun the_rectangle_handed_to_the_writer_is_unrotated_top_left_width_height() {
        val rect = PlacementGeometry.rectOf(placement())
        assertThat(rect.toList()).containsExactly(250f, 375f, 100f, 50f).inOrder()
    }

    @Test
    fun a_bottom_edge_near_a_rule_snaps_onto_it() {
        val p = placement(centreY = 420f) // bottom at 445
        val line = PageLine(leftPt = 200f, rightPt = 450f, yPt = 448f)
        val result = PlacementGeometry.snapped(p, listOf(line), pageWidth, pageHeight)
        assertThat(result.line).isEqualTo(line)
        assertThat(result.placement.bottomPt).isWithin(0.001f).of(448f)
    }

    @Test
    fun a_rule_too_far_away_is_not_snapped_to() {
        val p = placement(centreY = 420f)
        val line = PageLine(leftPt = 200f, rightPt = 450f, yPt = 470f)
        val result = PlacementGeometry.snapped(p, listOf(line), pageWidth, pageHeight)
        assertThat(result.line).isNull()
        assertThat(result.placement).isEqualTo(p)
    }

    @Test
    fun a_rule_the_placement_does_not_overlap_is_not_snapped_to() {
        val p = placement(centreY = 420f)
        val line = PageLine(leftPt = 500f, rightPt = 580f, yPt = 447f)
        assertThat(PlacementGeometry.snapped(p, listOf(line), pageWidth, pageHeight).line).isNull()
    }

    @Test
    fun a_rotated_placement_is_not_snapped() {
        val p = placement(centreY = 420f, rotation = 5f)
        val line = PageLine(leftPt = 200f, rightPt = 450f, yPt = 446f)
        assertThat(PlacementGeometry.snapped(p, listOf(line), pageWidth, pageHeight).line).isNull()
    }

    @Test
    fun a_placement_larger_than_the_page_is_fitted_to_it() {
        val fitted = PlacementGeometry.moved(placement(width = 1200f, height = 600f), 0f, 0f, pageWidth, pageHeight)
        assertThat(fitted.widthPt).isAtMost(pageWidth)
        assertThat(fitted.widthPt / fitted.heightPt).isWithin(0.001f).of(2f)
    }

    @Test
    fun signature_kind_names_fall_back_to_signature() {
        assertThat(SignatureKind.fromName("INITIALS")).isEqualTo(SignatureKind.INITIALS)
        assertThat(SignatureKind.fromName("SOMETHING_NEW")).isEqualTo(SignatureKind.SIGNATURE)
    }

    @Test
    fun a_placement_needs_a_page_a_size_and_an_asset() {
        assertThat(runCatching { placement(width = 0f) }.isFailure).isTrue()
        assertThat(runCatching { SignaturePlacement("", 0, 1f, 1f, 1f, 1f, 0f, "a") }.isFailure).isTrue()
        assertThat(runCatching { SignaturePlacement("x", -1, 1f, 1f, 1f, 1f, 0f, "a") }.isFailure).isTrue()
    }
}
