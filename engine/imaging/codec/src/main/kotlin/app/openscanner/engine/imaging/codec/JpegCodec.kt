// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult

/**
 * An interleaved 8-bit RGB image.
 *
 * `pixels` is `width * height * 3` bytes in row-major order, which is the one layout [JpegCodec] speaks.
 * There is deliberately no colour-space type here yet: this module exists to prove the native chain, and a
 * colour-space abstraction belongs with the imaging phase that needs it. When one arrives it replaces this
 * class rather than wrapping it.
 */
data class RgbImage(
    val width: Int,
    val height: Int,
    val pixels: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "an image must have positive dimensions, got ${width}x$height" }
        require(pixels.size == width * height * 3) {
            "expected ${width * height * 3} bytes for ${width}x$height RGB, got ${pixels.size}"
        }
    }

    // A data class with an array member needs these written out: the generated ones compare arrays by
    // identity, which would make two identical images unequal — so `assertEquals` on a decoded image would
    // fail for a reason that has nothing to do with the codec.
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is RgbImage &&
                    width == other.width &&
                    height == other.height &&
                    pixels.contentEquals(other.pixels)
            )

    override fun hashCode(): Int = 31 * (31 * width + height) + pixels.contentHashCode()
}

/**
 * JPEG encode and decode, on libjpeg-turbo 3.2.0 (M1 plan 1.1-21, ADR-0013).
 *
 * `third_party/libjpeg-turbo` holds the vendored release; `src/main/cpp/codec_probe.c` is the JNI bridge.
 * Nothing here touches the filesystem — the library is built with its in-memory source and destination
 * managers, so an encode goes from a `ByteArray` to a `ByteArray`.
 *
 * ## Why the API returns [OsResult]
 *
 * A JPEG decoder has a large set of failure modes that are not programmer errors: a truncated file, a
 * progressive file with a missing scan, a file that is not a JPEG at all. libjpeg reports each by calling
 * its error handler, and **a codec that turned those into an empty array would make "this file is corrupt"
 * indistinguishable from "the codec is broken"** — the same mistake `SearchProvider` records having made
 * once already. So a failure carries libjpeg's own message.
 *
 * ## Threading
 *
 * The native error record is thread-local, so concurrent calls do not confuse each other's messages. Two
 * calls on one thread are sequential by construction: each returns before the next begins.
 */
object JpegCodec {
    init {
        System.loadLibrary(LIBRARY_NAME)
    }

    /** The name of the shared library, which CMake's `add_library` target also uses. */
    const val LIBRARY_NAME: String = "os_codec"

    /** libjpeg's default, and a sane one for a scan: 75 is the standard quality/size trade. */
    const val DEFAULT_QUALITY: Int = 75

    /**
     * The libjpeg-turbo version compiled into the library.
     *
     * Read from the native side rather than from a Gradle file or from this project's docs, so a test can
     * assert that the tree vendored in `third_party/` is the one that ended up in the binary. A version read
     * from a build script would agree with itself even if the wrong sources had been compiled.
     */
    val libjpegVersion: String get() = nativeLibjpegVersion()

    /**
     * The `openscanner.native` mode this library was built under — `prebuilt` or `source`.
     *
     * For now the same value, because nothing is fetched; it stays because it is the one piece of build
     * configuration the native side can report, and the test that reads it is what caught
     * `-DOS_NATIVE_SOURCE=false` being passed where a mode name was expected.
     */
    val buildKind: String get() = nativeBuildKind()

    /**
     * Encodes [image] as a baseline JPEG.
     *
     * @param quality 1..100. libjpeg clamps outside that range itself; it is not an error.
     */
    fun encode(image: RgbImage, quality: Int = DEFAULT_QUALITY): OsResult<ByteArray> {
        val bytes = nativeEncode(image.pixels, image.width, image.height, quality)
        // An empty result is how the native side reports every failure, because a JNI function cannot throw
        // a Kotlin exception usefully. A *successful* encode is never empty — even a 1x1 JPEG carries
        // headers — so this separates the two cases without a second return channel.
        return if (bytes.isEmpty()) {
            OsResult.failure(OsError.Failed("error_jpeg_encode", IllegalStateException(nativeLastError())))
        } else {
            OsResult.success(bytes)
        }
    }

    /**
     * Decodes [jpeg] into RGB.
     *
     * The dimensions come back from the native side in the same call, so a caller never has to parse a JPEG
     * header to know how big the result is.
     */
    fun decode(jpeg: ByteArray): OsResult<RgbImage> {
        val info = IntArray(2)
        val pixels = nativeDecode(jpeg, info)
        return if (pixels.isEmpty() || info[0] <= 0 || info[1] <= 0) {
            OsResult.failure(OsError.Failed("error_jpeg_decode", IllegalStateException(nativeLastError())))
        } else {
            OsResult.success(RgbImage(width = info[0], height = info[1], pixels = pixels))
        }
    }

    private external fun nativeEncode(rgb: ByteArray, width: Int, height: Int, quality: Int): ByteArray

    private external fun nativeDecode(jpeg: ByteArray, outInfo: IntArray): ByteArray

    private external fun nativeLastError(): String

    private external fun nativeBuildKind(): String

    private external fun nativeLibjpegVersion(): String
}
