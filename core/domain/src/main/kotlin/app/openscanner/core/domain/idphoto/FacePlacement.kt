// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelImage

/**
 * A face found in a picture, in the picture's own pixels: its box, and its two eyes. The domain keeps its own type so that it does not
 * depend on the detector (A12c-315).
 */
data class Face(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val leftEyeX: Float,
    val leftEyeY: Float,
    val rightEyeX: Float,
    val rightEyeY: Float,
) {
    val height: Float get() = bottom - top
    val eyeX: Float get() = (leftEyeX + rightEyeX) / 2f
    val eyeY: Float get() = (leftEyeY + rightEyeY) / 2f
}

/** Finds the faces in a picture. Null when faces could not be looked for at all, which is not the same as there being none. */
fun interface FaceFinder {
    fun find(picture: PixelImage): List<Face>?
}

/** The frame as the screen sets it: the zoom, and the centre as shares of the picture (see [IdPhotoGeometry.cropFor]). */
data class Framing(val zoom: Float, val centreX: Float, val centreY: Float)

/**
 * Where a found face puts the frame (A12c-315). One face is placed: the frame is the preset's shape, the head fills the preset's share of
 * its height (the face's box stands for the head), the eyes sit on the preset's eye line, and the frame is centred between the eyes. No
 * face, or several, is named to the person rather than guessed at, and the frame stays where the person puts it.
 */
object FacePlacement {
    /** What the faces in a picture mean for framing. */
    enum class Finding { NONE, ONE, SEVERAL }

    fun findingOf(faces: List<Face>): Finding = when (faces.size) {
        0 -> Finding.NONE
        1 -> Finding.ONE
        else -> Finding.SEVERAL
    }

    /**
     * The crop for [face] on [preset], in the picture's pixels. Null when the box is empty. The box is taken as the head: a face box runs from
     * the eyebrows to the chin, a little less than a crown-to-chin head, and [HEAD_PER_BOX] is where that is corrected (to be measured on
     * device against the photographs the presets were written from).
     */
    fun cropFor(preset: IdPhotoPreset, face: Face): CropRect? {
        val head = face.height * HEAD_PER_BOX
        if (head <= 0f) return null
        val guide = IdPhotoGeometry.guide(preset)
        val height = head / guide.headShare
        val width = height * preset.aspect
        return CropRect(
            left = face.eyeX - width / 2f,
            top = face.eyeY - guide.eyeLine * height,
            width = width,
            height = height,
        )
    }

    /**
     * The zoom and centre that show [crop] in a picture of [sourceWidth] by [sourceHeight] for [preset]: the inverse of
     * [IdPhotoGeometry.cropFor], so the screen draws the frame that was computed. The zoom is kept inside the range the screen allows.
     */
    fun framingOf(sourceWidth: Int, sourceHeight: Int, preset: IdPhotoPreset, crop: CropRect): Framing {
        val fitHeight = minOf(sourceHeight.toFloat(), sourceWidth / preset.aspect)
        val zoom = (fitHeight / crop.height).coerceIn(IdPhotoGeometry.MIN_ZOOM, IdPhotoGeometry.MAX_ZOOM)
        return Framing(
            zoom = zoom,
            centreX = ((crop.left + crop.width / 2f) / sourceWidth).coerceIn(0f, 1f),
            centreY = ((crop.top + crop.height / 2f) / sourceHeight).coerceIn(0f, 1f),
        )
    }

    /** How many times the face box is the head. A calibration constant, not a measured value yet. */
    const val HEAD_PER_BOX: Float = 1f
}
