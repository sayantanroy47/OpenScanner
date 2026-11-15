// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import app.openscanner.core.testing.FakeImageOps
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.imaging.WarpResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/**
 * The letterhead hash, on synthetic pictures whose hashes are known from the construction: a left-to-right ramp has every comparison
 * "not lighter", and its inverse has every comparison "lighter", so the two hashes are opposite in all 64 bits.
 */
class LogoHashTest {
    private fun ramp(width: Int, height: Int, inverted: Boolean = false): PixelImage {
        val image = PixelImage(width, height, ByteArray(width * height * PixelImage.CHANNELS))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = x * 255 / (width - 1)
                val grey = if (inverted) 255 - value else value
                image.set(x, y, grey, grey, grey)
            }
        }
        return image
    }

    /** Squares of [square] pixels, alternately dark and light across the picture: every neighbouring pair of cells differs. */
    private fun checker(width: Int, height: Int, square: Int): PixelImage {
        val image = PixelImage(width, height, ByteArray(width * height * PixelImage.CHANNELS))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val grey = if ((x / square + y / square) % 2 == 0) 20 else 230
                image.set(x, y, grey, grey, grey)
            }
        }
        return image
    }

    /** A picture of seeded random grey, so the hash depends on every pixel and two seeds give unrelated hashes. */
    private fun noise(width: Int, height: Int, seed: Int): PixelImage {
        val random = Random(seed)
        val image = PixelImage(width, height, ByteArray(width * height * PixelImage.CHANNELS))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val grey = random.nextInt(256)
                image.set(x, y, grey, grey, grey)
            }
        }
        return image
    }

    // ------------------------------------------------------------------ the hash

    @Test
    fun `a ramp that gets darker to the right has no comparison lighter to its right, so every bit is zero`() {
        assertThat(LogoHash.dHash(ramp(90, 100))).isEqualTo(0L)
    }

    @Test
    fun `the inverse of a ramp has every comparison lighter, so every bit is one`() {
        assertThat(LogoHash.dHash(ramp(90, 100, inverted = true))).isEqualTo(-1L)
    }

    @Test
    fun `the same picture always gives the same hash`() {
        val picture = noise(120, 80, seed = 3)
        assertThat(LogoHash.dHash(picture)).isEqualTo(LogoHash.dHash(picture))
    }

    @Test
    fun `only the band at the top of the page is hashed, so what lies below it does not change the hash`() {
        val top = 40
        val withNoiseBelow = ramp(90, 100)
        val withBlankBelow = ramp(90, 100)
        for (y in top until 100) {
            for (x in 0 until 90) {
                withNoiseBelow.set(x, y, (x * 7 + y * 13) % 256, 0, 255 - (x % 256))
                withBlankBelow.set(x, y, 0, 0, 0)
            }
        }
        assertThat(LogoHash.dHash(withNoiseBelow, bandRows = top))
            .isEqualTo(LogoHash.dHash(withBlankBelow, bandRows = top))
    }

    @Test
    fun `a band larger than the picture is the whole picture, and a band of zero rows is treated as one row`() {
        val picture = ramp(90, 100)
        assertThat(LogoHash.dHash(picture, bandRows = 10_000)).isEqualTo(LogoHash.dHash(picture))
        assertThat(LogoHash.dHash(picture, bandRows = 0)).isEqualTo(LogoHash.dHash(picture, bandRows = 1))
    }

    @Test
    fun `a picture of squares has alternating cells, so its hash is not the ramp's`() {
        assertThat(LogoHash.dHash(checker(90, 100, square = 10))).isNotEqualTo(0L)
    }

    @Test
    fun `a picture too small for its grid is still hashed without failing`() {
        val tiny = PixelImage.filled(width = 2, height = 2, red = 10, green = 10, blue = 10)
        assertThat(LogoHash.dHash(tiny)).isEqualTo(0L)
    }

    // ------------------------------------------------------------------ the distance

    @Test
    fun `the distance counts the bits that differ, and nothing else`() {
        assertThat(LogoHash.distance(0L, 0L)).isEqualTo(0)
        assertThat(LogoHash.distance(0L, 0b1011L)).isEqualTo(3)
        assertThat(LogoHash.distance(0L, -1L)).isEqualTo(64)
        assertThat(LogoHash.distance(-1L, 0L)).isEqualTo(64)
    }

    @Test
    fun `two hashes are the same letterhead up to the threshold, and not beyond it`() {
        val ten = (1L shl LogoHash.MAX_DISTANCE) - 1
        val eleven = (1L shl (LogoHash.MAX_DISTANCE + 1)) - 1
        assertThat(LogoHash.same(0L, ten)).isTrue()
        assertThat(LogoHash.same(0L, eleven)).isFalse()
        assertThat(LogoHash.same(42L, 42L)).isTrue()
    }

    @Test
    fun `the inverse of a ramp is far from it, and a checkerboard is far from a ramp too`() {
        val ramp = LogoHash.dHash(ramp(90, 100))
        assertThat(LogoHash.same(ramp, LogoHash.dHash(ramp(90, 100, inverted = true)))).isFalse()
        assertThat(LogoHash.distance(ramp, LogoHash.dHash(checker(90, 100, square = 10)))).isGreaterThan(0)
    }

    @Test
    fun `unrelated pictures of noise are not the same letterhead`() {
        val first = LogoHash.dHash(noise(120, 80, seed = 1))
        val second = LogoHash.dHash(noise(120, 80, seed = 2))
        assertThat(LogoHash.same(first, second)).isFalse()
    }

    @Test
    fun `a blank top band, such as whitened paper, has no hash, so two blank pages never match`() {
        val blank = PixelImage(90, 100, ByteArray(90 * 100 * PixelImage.CHANNELS) { 0xFF.toByte() })
        assertThat(LogoHash.bandHash(blank, bandRows = 20)).isNull()
    }

    @Test
    fun `a band with a printed mark has a hash`() {
        assertThat(LogoHash.bandHash(ramp(90, 100), bandRows = 20)).isEqualTo(0L)
    }

    @Test
    fun `the threshold and the band fraction are the values the phase settled on`() {
        assertThat(LogoHash.MAX_DISTANCE).isEqualTo(10)
        assertThat(LogoHash.BAND_FRACTION).isEqualTo(0.2f)
    }

    /** An engine whose thumbnail is cancelled, as a caller's cancelled coroutine would find it. */
    private class CancelledThumbnails(images: ImageOps) : ImageOps by images {
        override suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int): WarpResult = throw CancellationException("cancelled")
    }

    private object NoCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? = null

        override fun encode(image: PixelImage, quality: Int): ByteArray? = null
    }

    @Test
    fun `a cancelled letterhead hash is cancelled, not answered with a hash`() = runTest {
        val thrown = runCatching {
            LogoHash.ofFirstPage(byteArrayOf(1, 2, 3), CancelledThumbnails(FakeImageOps()), NoCodec)
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }
}
