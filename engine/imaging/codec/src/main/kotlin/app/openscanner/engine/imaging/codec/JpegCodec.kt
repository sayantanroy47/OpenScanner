// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

/**
 * The native imaging codec (M1 plan 1.1-21, ADR-0013).
 *
 * The plan names this surface — `JpegCodec.encode`/`decode`, used by Phases 1.6 and 1.11 — and it exists
 * here so those phases have something to implement against. **The native side is not libjpeg-turbo yet**;
 * see the module's `build.gradle.kts` for why, and `src/main/cpp/codec_probe.c` for what it is instead.
 *
 * ## Why the library is loaded here rather than in a helper
 *
 * `System.loadLibrary` in the companion's `init` means the failure happens **once**, at class load, with a
 * message naming the missing library — instead of at each call site, where an `UnsatisfiedLinkError` looks
 * like a problem with the method being called. On a host JVM test this class fails to load at all, which is
 * correct: there is no Android `.so` to load, and that is why the round-trip test is an `androidTest`.
 */
object JpegCodec {
    init {
        System.loadLibrary(LIBRARY_NAME)
    }

    /**
     * The best available name for what this library is.
     *
     * For now it is the value of `OS_NATIVE_SOURCE` — `prebuilt` or `source` — because that is the one piece
     * of build information the native side can report and the one a test can assert. It becomes a real
     * libjpeg-turbo version string when the codec is real, and the test that reads it keeps working either
     * way, which is the point of asking the library rather than the Gradle file.
     */
    val buildKind: String get() = nativeBuildKind()

    /**
     * Sends [bytes] through the native library and returns what comes back.
     *
     * **Not an encode.** The name is kept from the plan's surface so Phases 1.6 and 1.11 can fill it in
     * without renaming a call site, and the KDoc is the part that must not be glossed over: this copies the
     * buffer across JNI and returns it, which is what proves the boundary works.
     */
    fun roundTrip(bytes: ByteArray): ByteArray = nativeRoundTrip(bytes)

    /** The native side's checksum of [bytes], so a caller can prove the buffer arrived intact. */
    fun checksum(bytes: ByteArray): Int = nativeChecksum(bytes)

    /** The name of the shared library, which CMake's `add_library` target also uses. */
    const val LIBRARY_NAME: String = "os_codec"

    private external fun nativeRoundTrip(input: ByteArray): ByteArray

    private external fun nativeChecksum(input: ByteArray): Int

    private external fun nativeBuildKind(): String
}
