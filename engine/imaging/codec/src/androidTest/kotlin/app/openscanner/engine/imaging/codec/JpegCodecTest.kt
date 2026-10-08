// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.OsError
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * JPEG encode and decode through libjpeg-turbo (M1 plan 1.1-21, ADR-0013).
 *
 * *Test:* emulator — round-trip encode/decode, which is the plan's acceptance criterion.
 *
 * **It must run on a device.** The library is an Android `.so`; a host JVM has nothing to load. That is why
 * `x86_64` is in `NATIVE_ABIS` rather than a formality — without it this criterion could be written and
 * never met in this repository.
 *
 * ## What each test is for
 *
 * A round trip alone is a weak test: it passes for a codec that mangles the image slightly, and for one
 * that ignores quality. So the assertions are chosen to fail for the specific mistakes a JPEG integration
 * makes:
 *
 * | Mistake | Which test fails |
 * |---|---|
 * | Wrong library compiled in | [theVendoredLibjpegTurboIsTheOneLinked] |
 * | Wrong buffer stride or channel order | [flatColoursSurviveAlmostExactly] |
 * | Quality parameter ignored | [lowerQualityProducesASmallerFile] |
 * | Dimensions not carried across JNI | [dimensionsSurviveTheRoundTrip] |
 * | A failure reported as an empty image | [garbageIsRejectedWithAMessage] |
 *
 * The last one matters most: a decoder that returns an empty array for a corrupt file makes "this file is
 * broken" indistinguishable from "the codec is broken".
 */
@RunWith(AndroidJUnit4::class)
class JpegCodecTest {
    @Test
    fun theVendoredLibjpegTurboIsTheOneLinked() {
        assertEquals(
            "3.2.0",
            JpegCodec.libjpegVersion,
            "The linked libjpeg-turbo is not the vendored 3.2.0. A version read from a Gradle file would " +
                "agree with itself even if `third_party/` had never been compiled.",
        )
    }

    @Test
    fun dimensionsSurviveTheRoundTrip() {
        // Non-square and not a multiple of the 8x8 JPEG block size, so an off-by-one in the stride shows up.
        listOf(1 to 1, 8 to 8, 17 to 5, 64 to 33).forEach { (width, height) ->
            val image = gradient(width, height)

            val decoded = JpegCodec.decode(JpegCodec.encode(image).getOrThrow()).getOrThrow()

            assertEquals(width, decoded.width, "width changed for a ${width}x$height image")
            assertEquals(height, decoded.height, "height changed for a ${width}x$height image")
            assertEquals(
                width * height * 3,
                decoded.pixels.size,
                "a ${width}x$height image decoded to the wrong number of bytes",
            )
        }
    }

    @Test
    fun flatColoursSurviveAlmostExactly() {
        // A flat colour is the case where JPEG error is smallest, so it is where a *large* error means a
        // real bug rather than compression: a channel swap, a stride error, or a colour-space conversion
        // done twice. A gradient would hide all three behind compression noise.
        val colour = Triple(200.toByte(), 40.toByte(), 90.toByte())
        val pixels = ByteArray(32 * 32 * 3).also { buffer ->
            for (index in buffer.indices step 3) {
                buffer[index] = colour.first
                buffer[index + 1] = colour.second
                buffer[index + 2] = colour.third
            }
        }
        val image = RgbImage(32, 32, pixels)

        val decoded = JpegCodec.decode(JpegCodec.encode(image, quality = 95).getOrThrow()).getOrThrow()

        // Chroma subsampling moves colour at this quality, so the tolerance is on the RGB triples rather
        // than exact equality — but it is tight enough that swapping red and blue fails it.
        for (index in decoded.pixels.indices step 3) {
            assertNear(colour.first, decoded.pixels[index], "red", index)
            assertNear(colour.second, decoded.pixels[index + 1], "green", index)
            assertNear(colour.third, decoded.pixels[index + 2], "blue", index)
        }
    }

    @Test
    fun aGradientComesBackCloseEnoughToBeTheSamePicture() {
        // The general case: a smooth ramp, where the mean error is the compression loss and a broken codec
        // would produce something far worse.
        val image = gradient(48, 48)

        val decoded = JpegCodec.decode(JpegCodec.encode(image, quality = 95).getOrThrow()).getOrThrow()

        var total = 0L
        for (index in image.pixels.indices) {
            total += abs(image.pixels[index] - decoded.pixels[index]).toLong()
        }
        val meanError = total.toDouble() / image.pixels.size

        assertTrue(
            meanError < 6.0,
            "the mean per-channel error is ${"%.2f".format(meanError)}, which is far more than JPEG loss at " +
                "quality 95. A channel swap or a stride error looks like this.",
        )
    }

    @Test
    fun lowerQualityProducesASmallerFile() {
        // The negative control for the whole suite: if `quality` were ignored, every test above would still
        // pass and the codec would be useless for the size presets Phase 1.11 needs.
        val image = gradient(96, 96)

        val high = JpegCodec.encode(image, quality = 95).getOrThrow()
        val low = JpegCodec.encode(image, quality = 20).getOrThrow()

        assertTrue(
            low.size < high.size,
            "quality 20 produced ${low.size} bytes and quality 95 produced ${high.size}. The quality " +
                "parameter is not reaching libjpeg.",
        )
    }

    @Test
    fun anEncodedFileIsActuallyAJpeg() {
        // The magic number is the cheapest check that the bytes are a JPEG rather than a raw copy, and it
        // costs nothing to assert. `FF D8` is SOI, which every JPEG begins with.
        val jpeg = JpegCodec.encode(gradient(16, 16)).getOrThrow()

        assertEquals(0xFF.toByte(), jpeg[0], "a JPEG begins with 0xFF (SOI)")
        assertEquals(0xD8.toByte(), jpeg[1], "a JPEG begins with 0xFFD8 (SOI)")
        assertEquals(0xFF.toByte(), jpeg[jpeg.size - 2], "a JPEG ends with 0xFF (EOI)")
        assertEquals(0xD9.toByte(), jpeg[jpeg.size - 1], "a JPEG ends with 0xFFD9 (EOI)")
    }

    @Test
    fun garbageIsRejectedWithAMessage() {
        // The failure path, and the reason this API returns `OsResult`. libjpeg reports a bad header through
        // its error handler; the test is as much that the handler does not longjmp through JNI as that the
        // call fails. If it did, this test would crash the process rather than fail.
        val notAJpeg = ByteArray(512) { index -> (index % 256).toByte() }

        val result = JpegCodec.decode(notAJpeg)

        val error = result.errorOrNull()
        assertTrue(error != null, "garbage decoded successfully, so the error path is not wired")
        assertTrue(
            (error as? OsError.Failed)?.cause?.message?.isNotBlank() == true,
            "the failure carried no message, so a corrupt file cannot be told from a broken codec",
        )
    }

    @Test
    fun aTruncatedFileIsRejectedRatherThanPartiallyDecoded() {
        // A file that starts as a valid JPEG and stops is the case a decoder is most likely to get wrong: it
        // has a header, so it passes the first check, and the failure arrives mid-scan.
        val jpeg = JpegCodec.encode(gradient(64, 64)).getOrThrow()
        val truncated = jpeg.copyOf(jpeg.size / 3)

        val result = JpegCodec.decode(truncated)

        // Either outcome is defensible — libjpeg can report the truncation or fill the missing rows with
        // grey — but a *silent* success with the wrong dimensions is not. This asserts the codec does not
        // invent an image.
        if (result.isSuccess) {
            val image = result.getOrThrow()
            assertEquals(64, image.width, "a truncated file decoded to a different width")
            assertEquals(64, image.height, "a truncated file decoded to a different height")
        } else {
            assertTrue((result.errorOrNull() as? OsError.Failed)?.cause?.message?.isNotBlank() == true)
        }
    }

    @Test
    fun theBuildModeIsReported() {
        // `buildKind` reads `OS_NATIVE_SOURCE`, which Gradle passes to CMake. It exists because the first
        // version of this define passed a *boolean* — `-DOS_NATIVE_SOURCE=false` — where a mode name was
        // expected, and only a test that asks the library could see it.
        val kind = JpegCodec.buildKind

        assertTrue(
            kind == "prebuilt" || kind == "source",
            "nativeBuildKind returned '$kind'; expected 'prebuilt' or 'source'",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /** A smooth RGB ramp, which is what a photograph's gradient looks like to a codec. */
    private fun gradient(width: Int, height: Int): RgbImage {
        val pixels = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = (y * width + x) * 3
                pixels[index] = ((x * 255) / maxOf(1, width - 1)).toByte()
                pixels[index + 1] = ((y * 255) / maxOf(1, height - 1)).toByte()
                pixels[index + 2] = (((x + y) * 255) / maxOf(1, width + height - 2)).toByte()
            }
        }
        return RgbImage(width, height, pixels)
    }

    private fun assertNear(expected: Byte, actual: Byte, channel: String, index: Int) {
        val delta = abs(expected - actual)
        assertTrue(
            delta <= 24,
            "the $channel channel at byte $index is $actual; expected about $expected. A swap of two " +
                "channels or a stride error looks like this, and JPEG loss at quality 95 does not.",
        )
    }
}
