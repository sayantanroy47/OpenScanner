// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import kotlin.math.max
import kotlin.math.min

/** A rectangle of the source picture, in its pixels. It may reach past the picture's edge; the part outside is left blank. */
data class CropRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/**
 * Where the head goes in an identity photograph (M1 1.20-02, FR-EDT-020).
 *
 * A passport photograph is a rule about proportions: the head, from the crown to the chin, has to fill a stated share of the
 * picture's height, centred, with room above it. So the whole job of framing is one rectangle cut from the person's photograph
 * with the preset's shape, placed so that the head's crown and chin land on two lines. The **guide** is those two lines for a
 * preset, as shares of the frame's height; the person moves and zooms the photograph under the guide until the head fits it
 * (which needs no face detector to be right), and [cropFromHead] does the same arithmetic from a head that something else has
 * found.
 */
object IdPhotoGeometry {
    /** Where the head sits in the frame: the crown and the chin, and the eye line between them, as shares of the frame's height. */
    data class Guide(val crown: Float, val chin: Float, val eyeLine: Float) {
        val headShare: Float get() = chin - crown
    }

    /**
     * The guide for [preset]: the head at the middle of the allowed range, with more room below it than above (the shoulders)
     * - a third of the free height above the crown - which is how an ICAO photograph is framed.
     */
    fun guide(preset: IdPhotoPreset): Guide {
        val head = preset.headTarget
        val crown = (1f - head) * ROOM_ABOVE
        return Guide(crown = crown, chin = crown + head, eyeLine = crown + head * EYE_LINE_IN_HEAD)
    }

    /**
     * The crop that puts a head found at [crownY] to [chinY] (source pixels), centred on [centreX], on the guide of [preset].
     * Null when the head is empty or upside down.
     */
    fun cropFromHead(preset: IdPhotoPreset, crownY: Float, chinY: Float, centreX: Float): CropRect? {
        val head = chinY - crownY
        if (head <= 0f) return null
        val guide = guide(preset)
        val height = head / guide.headShare
        val width = height * preset.aspect
        return CropRect(centreX - width / 2f, crownY - guide.crown * height, width, height)
    }

    /**
     * The crop a person has framed: the picture [sourceWidth] x [sourceHeight] seen through a frame of the preset's shape, at
     * [zoom] (1 is the largest frame that fits wholly inside the picture, 2 is half as big), with the frame's centre at
     * ([centreX], [centreY]) as shares of the picture. The centre is kept inside the picture, so the frame always holds part of
     * it - a person can pull a head toward the edge, not lose the photograph. Below a zoom of 1 the frame is larger than the
     * picture, and what lies outside the picture is filled with the preset's background.
     */
    fun cropFor(
        sourceWidth: Int,
        sourceHeight: Int,
        preset: IdPhotoPreset,
        zoom: Float,
        centreX: Float,
        centreY: Float,
    ): CropRect {
        val aspect = preset.aspect
        val fitHeight = min(sourceHeight.toFloat(), sourceWidth / aspect)
        val height = fitHeight / zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val width = height * aspect
        val cx = centreX.coerceIn(0f, 1f) * sourceWidth
        val cy = centreY.coerceIn(0f, 1f) * sourceHeight
        return CropRect(cx - width / 2f, cy - height / 2f, width, height)
    }

    /** The share of [crop]'s height that a head from [crownY] to [chinY] fills. */
    fun headShare(crop: CropRect, crownY: Float, chinY: Float): Float = (chinY - crownY) / max(1f, crop.height)

    /** True when [share] is inside what [preset] allows (a point of a percent is forgiven: nobody measures that finely). */
    fun conforms(preset: IdPhotoPreset, share: Float): Boolean =
        share * PERCENT >= preset.headMinPercent - TOLERANCE && share * PERCENT <= preset.headMaxPercent + TOLERANCE

    const val MIN_ZOOM = 0.5f
    /**
     * The closest zoom. A small face in a large photograph needs a frame much smaller than the photograph (a 60 px face in a 1200 px picture
     * is framed at about 12), so the ceiling is high enough that a face framed from its box is shown as framed, not clamped short of it.
     */
    const val MAX_ZOOM = 32f
    private const val ROOM_ABOVE = 0.32f
    private const val EYE_LINE_IN_HEAD = 0.45f
    private const val PERCENT = 100f
    private const val TOLERANCE = 1f
}
