// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Turns a camera's Y plane into an upright, cropped [LumaImage] (M1 1.3-01).
 *
 * A camera delivers luminance as a row-major plane whose rows are padded to `rowStride`, in the sensor's
 * orientation, covering more than the viewfinder shows. The detector wants none of that: it wants the
 * pixels the user sees, the right way up, tightly packed. Doing the conversion in one pass over the
 * plane (crop, un-pad and rotate together) is what keeps it cheap enough for a 15 Hz analysis stream.
 *
 * This is deliberately free of CameraX types so a padded-stride plane can be built in a unit test.
 */
object LumaFrames {
    /**
     * Copies the crop of [plane] into [out]'s buffer, rotated clockwise by [rotationDegrees] to upright.
     *
     * @param rowStride bytes between the start of one row and the next
     * @param pixelStride bytes between two pixels of the same row (1 for a real Y plane)
     * @param crop the region to keep, in the plane's own (unrotated) coordinates
     * @param rotationDegrees 0, 90, 180 or 270: how far the image must turn clockwise to be upright
     */
    fun copyUpright(
        plane: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        crop: CropRect,
        rotationDegrees: Int,
        out: LumaBuffer,
    ): LumaImage {
        require(rotationDegrees % 90 == 0) { "Rotation must be a multiple of 90, got $rotationDegrees" }
        require(crop.left >= 0 && crop.top >= 0 && crop.right <= width && crop.bottom <= height) {
            "Crop $crop does not fit a ${width}x$height plane"
        }
        val cw = crop.width
        val ch = crop.height
        val turns = ((rotationDegrees % 360) + 360) % 360 / 90
        val outW = if (turns % 2 == 0) cw else ch
        val outH = if (turns % 2 == 0) ch else cw
        val dst = out.reserve(outW * outH)
        val base = plane.position()
        // Each row is taken with one bulk read: a bounds-checked absolute get per pixel on a direct buffer costs
        // more than the copy itself. The duplicate leaves the caller's position alone.
        val source = plane.duplicate()
        val rowBytes = (cw - 1) * pixelStride + 1
        val row = out.reserveRow(rowBytes)
        // The loop reads the source in memory order (rows then columns) and scatters into the
        // destination, which is the cache-friendly direction: the source is the larger and strided side.
        for (sy in 0 until ch) {
            val rowStart = base + (crop.top + sy) * rowStride + crop.left * pixelStride
            source.position(rowStart)
            if (turns == 0 && pixelStride == 1) {
                source.get(dst, sy * outW, cw)
                continue
            }
            source.get(row, 0, rowBytes)
            for (sx in 0 until cw) {
                val value = row[sx * pixelStride]
                val di = when (turns) {
                    0 -> sy * outW + sx
                    1 -> sx * outW + (outW - 1 - sy)
                    2 -> (outH - 1 - sy) * outW + (outW - 1 - sx)
                    else -> (outH - 1 - sx) * outW + sy
                }
                dst[di] = value
            }
        }
        return LumaImage(outW, outH, dst, out)
    }
}

/** A region of a plane, in pixels, `right` and `bottom` exclusive. */
data class CropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    init {
        require(right > left && bottom > top) { "An empty crop: $this" }
    }
}

/** A reusable byte buffer that grows once and is then reused for every frame of the same size. */
class LumaBuffer {
    private var bytes = ByteArray(0)
    private var row = ByteArray(0)

    internal fun reserve(size: Int): ByteArray {
        if (bytes.size != size) bytes = ByteArray(size)
        return bytes
    }

    /** A scratch row of at least [size] bytes for [LumaFrames.copyUpright]'s bulk reads; it only grows. */
    internal fun reserveRow(size: Int): ByteArray {
        if (row.size < size) row = ByteArray(size)
        return row
    }
}

/**
 * A fixed set of [LumaBuffer]s shared between the analyzer thread (which fills one) and the detector
 * thread (which reads it), so a 30 fps stream does not allocate a frame per tick.
 *
 * [acquire] returns null when every buffer is in flight, which is the signal to drop the frame: the
 * detector is behind, and the newest frame is worth more than an old one.
 */
class LumaPool(count: Int = 3) {
    private val free = ConcurrentLinkedQueue<LumaBuffer>().apply { repeat(count) { add(LumaBuffer()) } }

    fun acquire(): LumaBuffer? = free.poll()

    fun release(buffer: LumaBuffer) {
        free.add(buffer)
    }

    /** Hands back the buffer a frame was copied into; a frame that was not pooled is ignored. */
    fun release(frame: LumaImage) {
        frame.owner?.let(::release)
    }
}
