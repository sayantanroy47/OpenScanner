// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The native imaging codec (M1 plan 1.1-21, ADR-0013).
 *
 * It exists to prove the native toolchain end to end — the NDK, CMake, the ABIs, the JNI bridge and a round
 * trip on the emulator — before any real imaging phase depends on it. `JpegCodec` is the surface the plan
 * names; **its native side is not libjpeg-turbo yet**, and this module says so rather than implying
 * otherwise.
 *
 * ## Why it is not libjpeg-turbo yet
 *
 * The plan puts libjpeg-turbo 3.2.0 in `third_party/libjpeg-turbo`. That directory does not exist here and
 * the library is not vendored, so building it means fetching its sources at build time — which this project
 * does not do, for the same reason `tools/eval:fetch` refuses to: a build that reaches the network is a
 * build that fails when the network does.
 *
 * So this module proves everything *except* the codec: that the convention configures the pinned NDK, that
 * CMake compiles a shared library for three ABIs, that JNI binds it, and that the emulator can call it. The
 * `.so` name and the `JpegCodec` surface are the ones libjpeg-turbo will use, so vendoring it is a
 * `CMakeLists.txt` change and a source drop rather than a redesign.
 */
plugins {
    // The native convention: NDK 28.2.13676358, CMake, the three ABIs and `-DOS_NATIVE_SOURCE`.
    id("openscanner.android.native")
}

dependencies {
    api(project(":engine:imaging:api"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core)

    androidTestImplementation(libs.androidx.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
}
