// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPresets
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A12c-315: a found face is placed on the preset's guide, and no face or several faces are named rather than guessed at. */
class FacePlacementTest {
    private val preset = IdPhotoPresets.byId("us_passport_visa")!!

    /** A synthetic detection: the box 400 to 500 across and 300 to 480 down (180 tall), the eyes at y 360, x 430 and 470. */
    private val face = Face(
        left = 400f,
        top = 300f,
        right = 500f,
        bottom = 480f,
        leftEyeX = 430f,
        leftEyeY = 360f,
        rightEyeX = 470f,
        rightEyeY = 360f,
    )

    @Test
    fun no_face_and_several_faces_are_named_and_one_face_is_placed() {
        assertThat(FacePlacement.findingOf(emptyList())).isEqualTo(FacePlacement.Finding.NONE)
        assertThat(FacePlacement.findingOf(listOf(face))).isEqualTo(FacePlacement.Finding.ONE)
        assertThat(FacePlacement.findingOf(listOf(face, face.copy(left = 0f, right = 80f)))).isEqualTo(FacePlacement.Finding.SEVERAL)
    }

    @Test
    fun the_head_fills_the_preset_share_of_the_frame_and_the_frame_has_the_preset_shape() {
        val crop = FacePlacement.cropFor(preset, face)!!
        val guide = IdPhotoGeometry.guide(preset)

        assertThat(IdPhotoGeometry.headShare(crop, face.top, face.bottom)).isWithin(1e-3f).of(guide.headShare)
        assertThat(crop.width / crop.height).isWithin(1e-3f).of(preset.aspect)
    }

    @Test
    fun the_eyes_sit_on_the_preset_eye_line_and_the_frame_is_centred_between_them() {
        val crop = FacePlacement.cropFor(preset, face)!!
        val guide = IdPhotoGeometry.guide(preset)

        assertThat((face.eyeY - crop.top) / crop.height).isWithin(1e-3f).of(guide.eyeLine)
        assertThat(crop.left + crop.width / 2f).isWithin(1e-2f).of(450f)
    }

    @Test
    fun an_empty_box_is_no_face_to_place() {
        assertThat(FacePlacement.cropFor(preset, face.copy(top = 480f))).isNull()
    }

    @Test
    fun the_framing_that_shows_a_crop_inside_the_picture_gives_that_crop_back() {
        val crop = IdPhotoGeometry.cropFor(800, 1000, preset, 2f, 0.5f, 0.5f)

        val framing = FacePlacement.framingOf(800, 1000, preset, crop)
        val shown = IdPhotoGeometry.cropFor(800, 1000, preset, framing.zoom, framing.centreX, framing.centreY)

        assertThat(framing.zoom).isWithin(1e-3f).of(2f)
        assertThat(shown.left).isWithin(1e-2f).of(crop.left)
        assertThat(shown.top).isWithin(1e-2f).of(crop.top)
        assertThat(shown.height).isWithin(1e-2f).of(crop.height)
    }

    /** R11a-001: a 60 px face in a 1200 px picture is framed at about zoom 12; the old ceiling of 8 showed the head at 40 % of the frame. */
    @Test
    fun a_small_face_is_shown_at_the_frame_it_was_placed_in_not_clamped_short_of_it() {
        val small = Face(
            left = 590f,
            top = 500f,
            right = 650f,
            bottom = 560f,
            leftEyeX = 605f,
            leftEyeY = 520f,
            rightEyeX = 635f,
            rightEyeY = 520f,
        )
        val crop = FacePlacement.cropFor(preset, small)!!

        val framing = FacePlacement.framingOf(1200, 1200, preset, crop)
        val shown = IdPhotoGeometry.cropFor(1200, 1200, preset, framing.zoom, framing.centreX, framing.centreY)

        assertThat(framing.zoom).isWithin(1e-3f).of(1200f / crop.height)
        assertThat(shown.height).isWithin(1e-2f).of(crop.height)
        assertThat(IdPhotoGeometry.headShare(shown, small.top, small.bottom)).isWithin(1e-3f).of(IdPhotoGeometry.guide(preset).headShare)
    }
}
