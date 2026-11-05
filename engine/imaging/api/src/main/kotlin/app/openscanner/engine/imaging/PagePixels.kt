// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

/**
 * A page's picture as it passes from one step of a render to the next (A2-D05).
 *
 * Each step used to decode the JPEG the step before had written and write a new one, and every generation of JPEG cost
 * 0.5 to 4.4 dB of the page (A2 measured it on real scans). A render now hands the decoded picture from step to step and
 * encodes it once, at the end, at the quality the render was asked for.
 *
 * Who owns what: a pixel operation of [ImageOps] never changes or closes the picture it is given. It returns a new picture, or
 * the same one when it had nothing to do, and the caller closes each picture as soon as nothing needs it, on every path. One
 * page's working pictures are the most a render ever holds.
 */
interface PagePixels : AutoCloseable {
    /** The width of the upright picture, or 0 when it is still encoded and has not been measured. */
    val widthPx: Int

    /** The height of the upright picture, or 0 when it is still encoded and has not been measured. */
    val heightPx: Int

    /**
     * The picture as a JPEG at [quality] (1 to 100), or null when it cannot be encoded. A picture that is still in its encoded
     * form ([EncodedPixels]) is returned as it is, whatever [quality]: it is already a JPEG, and a second encode is the very loss
     * this type exists to avoid.
     */
    fun encode(quality: Int): ByteArray?

    /**
     * The picture as RGB pixels, read without encoding it, or null when it is still in its encoded form (the caller decodes
     * [EncodedPixels.jpeg] with a [PixelCodec]) or cannot be read. The result belongs to the caller, and reading it never
     * changes this picture, so a step that works on pixels can take a picture held by the step before without a JPEG round trip.
     */
    fun toPixelImage(): PixelImage? = null

    /** Gives the picture's memory back. Safe to call more than once. */
    override fun close()
}

/**
 * A picture held as RGB pixels between steps (A2-D05): what a recipe operation hands on. Nothing encodes it until the render's
 * last step, so a page with recipe operations loses one JPEG generation, like every other page. [encode] uses the codec the
 * operations decode with. There is no native memory to give back.
 */
class PixelImagePixels(
    val image: PixelImage,
    private val codec: PixelCodec,
) : PagePixels {
    override val widthPx: Int get() = image.width

    override val heightPx: Int get() = image.height

    override fun encode(quality: Int): ByteArray? = codec.encode(image, quality.coerceIn(1, 100))

    override fun toPixelImage(): PixelImage = image

    override fun close() = Unit
}

/**
 * A picture still in its encoded form: the original before any step has decoded it, or what an [ImageOps] that keeps no pixels
 * of its own (a test's) passes between steps. Nothing is held but the bytes, so [close] has nothing to give back.
 */
class EncodedPixels(
    val jpeg: ByteArray,
    override val widthPx: Int = 0,
    override val heightPx: Int = 0,
) : PagePixels {
    override fun encode(quality: Int): ByteArray = jpeg

    override fun close() = Unit
}

/**
 * The quality a picture held as pixels is encoded at when a step that only reads JPEG bytes needs it mid-render (the recipe
 * operations, which decode through their own codec). Near-lossless, so that hand-off costs a small fraction of a q92 generation.
 */
const val HANDOFF_QUALITY: Int = 100

/**
 * [this] picture through an operation on JPEG bytes, for the [ImageOps] whose pixel operations are not their own: the bytes go
 * in, and the bytes that come out are the next picture. The same picture comes back when the operation returned its input.
 */
internal suspend fun PagePixels.throughBytes(operation: suspend (ByteArray) -> WarpResult): PagePixels {
    val jpeg = (this as? EncodedPixels)?.jpeg ?: encode(HANDOFF_QUALITY) ?: return this
    val result = operation(jpeg)
    return if (result.jpeg === jpeg) this else EncodedPixels(result.jpeg, result.widthPx, result.heightPx)
}
