// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfPathOverlay
import app.openscanner.engine.signature.InkShapes
import app.openscanner.engine.signature.SignaturePlacement
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignatureOverlayModelTest {
    private fun placement(
        id: String = "p1",
        page: Int = 2,
        centreX: Float = 300f,
        centreY: Float = 400f,
        width: Float = 100f,
        height: Float = 50f,
        rotation: Float = 0f,
        asset: String = "a1",
    ) = SignaturePlacement(
        id = id,
        pageIndex = page,
        centreXPt = centreX,
        centreYPt = centreY,
        widthPt = width,
        heightPt = height,
        rotationDegrees = rotation,
        assetId = asset,
    )

    @Test
    fun a_placement_survives_the_trip_through_its_row() {
        val original = placement(rotation = -35.5f)
        val row = SignatureOverlayModel.recordOf(original, DocumentId("doc"))
        assertThat(row.documentId).isEqualTo("doc")
        assertThat(SignatureOverlayModel.placementOf(row)).isEqualTo(original)
    }

    @Test
    fun the_overlay_rectangle_is_the_unrotated_box_from_its_centre() {
        val row = SignatureOverlayModel.recordOf(placement(), DocumentId("doc"))
        val overlay = SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(1, 2)))
        assertThat(overlay).hasSize(1)
        val rect = overlay[0].rect
        assertThat(rect.left).isWithin(0.001f).of(250f)
        assertThat(rect.top).isWithin(0.001f).of(375f)
        assertThat(rect.right).isWithin(0.001f).of(350f)
        assertThat(rect.bottom).isWithin(0.001f).of(425f)
        assertThat(overlay[0].pageIndex).isEqualTo(2)
        assertThat(overlay[0].rotationDegrees).isEqualTo(0f)
    }

    @Test
    fun the_overlay_carries_the_rotation_the_screen_showed() {
        val row = SignatureOverlayModel.recordOf(placement(rotation = 42f), DocumentId("doc"))
        val overlay = SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(9)))
        assertThat(overlay[0].rotationDegrees).isEqualTo(42f)
    }

    @Test
    fun a_placement_whose_picture_is_missing_stops_the_whole_write() {
        val row = SignatureOverlayModel.recordOf(placement(), DocumentId("doc"))
        val failure = runCatching { SignatureOverlayModel.overlaysFor(listOf(row), emptyMap()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun each_placement_gets_its_own_picture() {
        val rows = listOf(
            SignatureOverlayModel.recordOf(placement(id = "p1", asset = "a1"), DocumentId("doc")),
            SignatureOverlayModel.recordOf(placement(id = "p2", asset = "a2", page = 0), DocumentId("doc")),
        )
        val overlays = SignatureOverlayModel.overlaysFor(
            rows,
            mapOf("a1" to byteArrayOf(1), "a2" to byteArrayOf(2, 2)),
        )
        assertThat(overlays.map { (it as app.openscanner.engine.pdf.PdfImageOverlay).png.size }).containsExactly(1, 2).inOrder()
        assertThat(overlays.map { it.pageIndex }).containsExactly(2, 0).inOrder()
    }

    @Test
    fun no_placements_write_no_overlays() {
        assertThat(SignatureOverlayModel.overlaysFor(emptyList<SignaturePlacementRecord>(), emptyMap())).isEmpty()
    }

    @Test
    fun a_screen_distance_becomes_points_at_the_zoom() {
        assertThat(SignatureOverlayModel.pointsOf(150f, 1.5f)).isWithin(0.001f).of(100f)
        assertThat(SignatureOverlayModel.pointsOf(150f, 0f)).isEqualTo(0f)
    }

    @Test
    fun a_corner_dragged_by_half_the_diagonal_doubles_the_picture_so_the_corner_stays_under_the_finger() {
        // A 100 by 50 picture resized about its centre has its corner at (50, 25) from the centre. A drag of (50, 25) takes the
        // corner to (100, 50), which is the corner of a 200 by 100 picture: twice the size.
        val factor = SignatureOverlayModel.scaleFactorOf(dxPt = 50f, dyPt = 25f, widthPt = 100f, heightPt = 50f)
        assertThat(factor).isWithin(0.001f).of(2f)
    }

    @Test
    fun a_corner_dragged_inward_shrinks_the_picture_and_never_to_nothing() {
        val smaller = SignatureOverlayModel.scaleFactorOf(dxPt = -25f, dyPt = -12.5f, widthPt = 100f, heightPt = 50f)
        assertThat(smaller).isWithin(0.001f).of(0.5f)
        val nothing = SignatureOverlayModel.scaleFactorOf(dxPt = -10_000f, dyPt = 0f, widthPt = 100f, heightPt = 50f)
        assertThat(nothing).isGreaterThan(0f)
    }

    @Test
    fun a_zero_sized_picture_does_not_scale() {
        assertThat(SignatureOverlayModel.scaleFactorOf(5f, 5f, 0f, 0f)).isEqualTo(1f)
    }

    @Test
    fun the_knob_turns_the_picture_by_the_angle_the_finger_swept_about_its_centre() {
        // From straight above the centre to straight right of it is a quarter turn clockwise, at any distance from the centre.
        assertThat(SignatureOverlayModel.sweptAngle(0f, -80f, 30f, 0f)).isWithin(0.01f).of(90f)
        // And back again is a quarter turn the other way.
        assertThat(SignatureOverlayModel.sweptAngle(30f, 0f, 0f, -80f)).isWithin(0.01f).of(-90f)
    }

    @Test
    fun a_drag_across_the_bottom_of_the_circle_is_a_small_turn_not_nearly_a_full_one() {
        // Just left of straight down (-179 degrees) to just right of it (179 degrees) is two degrees anticlockwise.
        val turn = SignatureOverlayModel.sweptAngle(-1.745f, 100f, 1.745f, 100f)
        assertThat(turn).isWithin(0.05f).of(-2f)
    }

    @Test
    fun a_finger_on_the_centre_turns_nothing() {
        assertThat(SignatureOverlayModel.sweptAngle(0f, 0f, 10f, 0f)).isEqualTo(0f)
        assertThat(SignatureOverlayModel.sweptAngle(10f, 0f, 0f, 0f)).isEqualTo(0f)
    }

    @Test
    fun a_chosen_colour_recolours_the_picture_that_is_written() {
        val row = SignatureOverlayModel.recordOf(placement().copy(colourRgb = 0xB3261E), DocumentId("doc"))
        val seen = mutableListOf<Int>()
        val overlays = SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(1))) { png, rgb ->
            seen += rgb
            png + byteArrayOf(9)
        }
        assertThat(seen).containsExactly(0xB3261E)
        assertThat((overlays.single() as app.openscanner.engine.pdf.PdfImageOverlay).png.toList())
            .containsExactly(1.toByte(), 9.toByte()).inOrder()
    }

    @Test
    fun a_picture_with_no_chosen_colour_is_written_as_it_was_made() {
        val row = SignatureOverlayModel.recordOf(placement(), DocumentId("doc"))
        val overlays = SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(4))) { _, _ ->
            error("no recolour is wanted")
        }
        assertThat((overlays.single() as app.openscanner.engine.pdf.PdfImageOverlay).png.toList()).containsExactly(4.toByte())
    }

    @Test
    fun a_drawn_signature_is_written_as_its_shapes_in_the_placement_colour_or_the_ink_it_was_drawn_in() {
        val drawn = mapOf("a1" to InkShapes(colour = 0x1B2A4A, polygons = listOf(floatArrayOf(0f, 0f, 1f, 0f, 0.5f, 1f))))
        val kept = SignatureOverlayModel.recordOf(placement(), DocumentId("doc"))
        val chosen = SignatureOverlayModel.recordOf(placement(id = "p2").copy(colourRgb = 0xB3261E), DocumentId("doc"))
        val overlays = SignatureOverlayModel.overlaysFor(listOf(kept, chosen), mapOf("a1" to byteArrayOf(1)), drawn) { _, _ ->
            error("a drawn signature is written as paths, so its picture is not recoloured")
        }
        val keptPath = overlays[0] as PdfPathOverlay
        assertThat(keptPath.rgb).isEqualTo(0x1B2A4A)
        assertThat(keptPath.polygons.single().toList()).containsExactly(0f, 0f, 1f, 0f, 0.5f, 1f).inOrder()
        assertThat(keptPath.rect.left).isWithin(0.001f).of(250f)
        assertThat((overlays[1] as PdfPathOverlay).rgb).isEqualTo(0xB3261E)
    }

    @Test
    fun a_picture_without_shapes_is_still_written_as_a_picture() {
        val row = SignatureOverlayModel.recordOf(placement(), DocumentId("doc"))
        val overlays = SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(4)), emptyMap())
        assertThat(overlays.single()).isInstanceOf(PdfImageOverlay::class.java)
    }

    @Test
    fun a_picture_that_cannot_be_recoloured_stops_the_write() {
        val row = SignatureOverlayModel.recordOf(placement().copy(colourRgb = 0), DocumentId("doc"))
        val failure = runCatching {
            SignatureOverlayModel.overlaysFor(listOf(row), mapOf("a1" to byteArrayOf(1))) { _, _ -> null }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun a_date_stamp_is_written_as_text_in_its_colour_or_black() {
        val stamp = placement().copy(assetId = null, stampText = "17 Oct 2026", colourRgb = 0x1F4FBF)
        val black = placement(id = "s2").copy(assetId = null, stampText = "2026-10-17", colourRgb = null)
        val overlays = SignatureOverlayModel.overlaysFor(
            listOf(SignatureOverlayModel.recordOf(stamp, DocumentId("doc")), SignatureOverlayModel.recordOf(black, DocumentId("doc"))),
            emptyMap(),
        )
        val first = overlays[0] as app.openscanner.engine.pdf.PdfTextOverlay
        assertThat(first.text).isEqualTo("17 Oct 2026")
        assertThat(first.rgb).isEqualTo(0x1F4FBF)
        assertThat(first.rect.left).isWithin(0.001f).of(250f)
        val second = overlays[1] as app.openscanner.engine.pdf.PdfTextOverlay
        assertThat(second.rgb).isEqualTo(0)
    }

    @Test
    fun a_stamp_needs_no_picture_so_none_is_looked_up() {
        val stamp = SignatureOverlayModel.recordOf(placement().copy(assetId = null, stampText = "OK"), DocumentId("doc"))
        val overlays = SignatureOverlayModel.overlaysFor(listOf(stamp), emptyMap())
        assertThat(overlays.single()).isInstanceOf(app.openscanner.engine.pdf.PdfTextOverlay::class.java)
    }

    @Test
    fun a_stamp_and_a_colour_survive_the_trip_through_their_row() {
        val original = placement().copy(assetId = null, stampText = "APPROVED", colourRgb = 0xB3261E)
        val row = SignatureOverlayModel.recordOf(original, DocumentId("doc"))
        assertThat(row.stampText).isEqualTo("APPROVED")
        assertThat(row.colourRgb).isEqualTo(0xB3261E)
        assertThat(SignatureOverlayModel.placementOf(row)).isEqualTo(original)
    }

    @Test
    fun the_angle_of_a_point_is_zero_straight_up_and_clockwise_on_the_screen() {
        assertThat(SignatureOverlayModel.angleOf(0f, -10f)).isWithin(0.001f).of(0f)
        assertThat(SignatureOverlayModel.angleOf(10f, 0f)).isWithin(0.001f).of(90f)
        assertThat(SignatureOverlayModel.angleOf(0f, 10f)).isWithin(0.001f).of(180f)
        assertThat(SignatureOverlayModel.angleOf(-10f, 0f)).isWithin(0.001f).of(-90f)
    }
}
