// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The native toolchain's round trip (M1 plan 1.1-21, ADR-0013).
 *
 * *Test:* emulator — round-trip encode/decode, which is what the plan asks for and what this is.
 *
 * **It must run on a device, and it must run on `x86_64`.** The library is an Android `.so`; a host JVM has
 * nothing to load. That is why `NATIVE_ABIS` in the build logic includes `x86_64` at all — without it this
 * test could be written and never run in this repository, and the plan's own acceptance criterion would be
 * unmet while looking complete.
 *
 * ## What each test is actually for
 *
 * The value of this file is not that a buffer survives a round trip. It is that **each link in the chain
 * fails loudly and specifically** if it breaks:
 *
 * | Link | What fails, and with what message |
 * |---|---|
 * | NDK + CMake + ABI | `UnsatisfiedLinkError: dlopen failed: library "libos_codec.so" not found` |
 * | JNI symbol name | `UnsatisfiedLinkError: No implementation found for ...nativeRoundTrip` |
 * | Buffer handling | a content or length mismatch, in this test |
 * | `OS_NATIVE_SOURCE` reaching C | `nativeBuildKind` returns `unknown` |
 *
 * Each of those is a different mistake with a different fix, and a test that only did the round trip would
 * report all four as "something is wrong with native".
 */
@RunWith(AndroidJUnit4::class)
class NativeRoundTripTest {
    @Test
    fun theLibraryLoadsAndReportsHowItWasBuilt() {
        // `System.loadLibrary` runs when `JpegCodec` is first touched, so reaching this line at all means
        // the NDK built the library for this ABI and the APK packaged it. The value then proves the CMake
        // define crossed from Gradle to C — the `openscanner.native` property is otherwise inert.
        val kind = JpegCodec.buildKind

        assertTrue(
            kind == "prebuilt" || kind == "source",
            "nativeBuildKind returned '$kind'. It reads the OS_NATIVE_SOURCE define, so 'unknown' means " +
                "CMakeLists.txt did not forward the value Gradle passed.",
        )
    }

    @Test
    fun abufferSurvivesTheRoundTrip() {
        // Sized to be awkward rather than round: an off-by-one in the length handling shows up at 1, 0 and
        // 4097 bytes and hides at 1024.
        listOf(0, 1, 2, 255, 256, 1024, 4097).forEach { size ->
            val input = ByteArray(size) { index -> (index % 251).toByte() }

            val output = JpegCodec.roundTrip(input)

            assertEquals(size, output.size, "a $size-byte buffer came back as ${output.size} bytes")
            assertContentEquals(input, output, "a $size-byte buffer came back with different contents")
        }
    }

    @Test
    fun theNativeSideSeesTheSameBytesKotlinSent() {
        // The round trip alone would pass if both directions were wrong in the same way. Asking C to hash
        // what it received and hashing the same bytes in Kotlin is a check that cannot cancel out.
        val input = ByteArray(2048) { index -> (index * 7 % 256).toByte() }

        val nativeHash = JpegCodec.checksum(input)

        assertEquals(
            fnv1a(input),
            nativeHash,
            "the native checksum differs from Kotlin's, so the bytes C received are not the bytes sent",
        )
        assertNotEquals(0, nativeHash, "a zero hash means C received nothing")
    }

    @Test
    fun theChecksumDistinguishesDifferentBuffers() {
        // The negative control for the test above: a `nativeChecksum` that always returned the same value
        // would pass it, and this is what stops that.
        val first = ByteArray(64) { 1 }
        val second = ByteArray(64) { 2 }

        assertNotEquals(
            JpegCodec.checksum(first),
            JpegCodec.checksum(second),
            "two different buffers hashed the same, so the checksum proves nothing about the bytes",
        )
    }

    /** FNV-1a, matching `os_checksum` in `codec_probe.c`. */
    private fun fnv1a(bytes: ByteArray): Int {
        var hash = 2166136261u
        bytes.forEach { byte ->
            hash = hash xor (byte.toInt() and 0xFF).toUInt()
            hash *= 16777619u
        }
        return hash.toInt()
    }
}
