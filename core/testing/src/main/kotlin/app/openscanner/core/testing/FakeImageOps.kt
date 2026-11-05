// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.BilevelResult
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.imaging.RedactRegion
import app.openscanner.engine.imaging.SheetPiece
import app.openscanner.engine.imaging.WarpResult

/**
 * An [ImageOps] for tests that need *an* engine, not a good one: every operation appends one byte naming itself, so a
 * test can read from the output which operations ran and in what order, and nothing decodes a picture.
 *
 * It lives here and never in a `src/main` of a shipped module (1.1-04): the real engine is `AndroidImageOps`, and the
 * device lane proves that one on the platform it runs on.
 */
class FakeImageOps : ImageOps {
    override val engineVersion: String = "fake-1"

    /** Every call, as `name`, in order. */
    val calls = mutableListOf<String>()

    private fun result(name: String, jpeg: ByteArray, marker: Int) =
        WarpResult(jpeg + byteArrayOf(marker.toByte()), WIDTH, HEIGHT).also { calls += name }

    override suspend fun warp(jpeg: ByteArray, quad: Quad, outWidthPx: Int) = result("warp", jpeg, 1)

    override suspend fun analyse(jpeg: ByteArray): PageAnalysis {
        calls += "analyse"
        val count = WIDTH * HEIGHT
        return PageAnalysis(
            WIDTH,
            HEIGHT,
            ByteArray(count) { 200.toByte() },
            ByteArray(count) { 128.toByte() },
            ByteArray(count) { 128.toByte() },
        )
    }

    override suspend fun rotate(jpeg: ByteArray, degrees: Int) = result("rotate", jpeg, 2)

    override suspend fun straighten(jpeg: ByteArray, degrees: Float) = result("straighten", jpeg, 3)

    override suspend fun applyFilter(jpeg: ByteArray, filter: FilterRef, adjust: Adjustments) =
        result("filter:${filter.id}", jpeg, 4)

    override suspend fun compose(jpeg: ByteArray, pageSize: PageSize) = result("compose", jpeg, 5)

    /** The sheets made, as `(widthPx, heightPx, pieces)`, so a test can read the geometry that was asked for. */
    val sheets = mutableListOf<Triple<Int, Int, List<SheetPiece>>>()

    override suspend fun composeSheet(widthPx: Int, heightPx: Int, pieces: List<SheetPiece>): WarpResult {
        sheets += Triple(widthPx, heightPx, pieces)
        calls += "composeSheet"
        return WarpResult(byteArrayOf(7), widthPx, heightPx)
    }

    /** The re-encodes asked for, as `(maxLongEdgePx, quality)`. */
    val reencodes = mutableListOf<Pair<Int, Int>>()

    override suspend fun reencode(jpeg: ByteArray, maxLongEdgePx: Int, quality: Int): WarpResult {
        reencodes += maxLongEdgePx to quality
        calls += "reencode"
        // One byte, so it is smaller than any picture it is given, as a lower-quality encode is.
        return WarpResult(byteArrayOf(8), WIDTH, HEIGHT)
    }

    /** The bilevel pages asked for, as the longest edge each was limited to, from either form (bytes or pixels). */
    val bilevels = mutableListOf<Int>()

    /** The bilevel pages asked for as pixels, as the `(widthPx, heightPx)` of the picture given. */
    val pixelBilevels = mutableListOf<Pair<Int, Int>>()

    override suspend fun bilevel(jpeg: ByteArray, maxLongEdgePx: Int): BilevelResult {
        bilevels += maxLongEdgePx
        calls += "bilevel"
        return whitePage()
    }

    override suspend fun bilevel(pixels: PixelImage, maxLongEdgePx: Int): BilevelResult {
        bilevels += maxLongEdgePx
        pixelBilevels += pixels.width to pixels.height
        calls += "bilevel"
        return whitePage()
    }

    /** The same white result for either form, so a test sees one behaviour whichever path the code took. */
    private fun whitePage() = BilevelResult(ByteArray(((WIDTH + 7) / 8) * HEIGHT) { 0xFF.toByte() }, WIDTH, HEIGHT)

    /** The redactions asked for, as the input picture's bytes and the regions painted over it. */
    val redactions = mutableListOf<Pair<ByteArray, List<RedactRegion>>>()

    override suspend fun redact(jpeg: ByteArray, regions: List<RedactRegion>): WarpResult {
        redactions += jpeg to regions
        return result("redact", jpeg, 7)
    }

    override suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int) = result("thumbnail", jpeg, 6)

    private companion object {
        const val WIDTH = 8
        const val HEIGHT = 8
    }
}
