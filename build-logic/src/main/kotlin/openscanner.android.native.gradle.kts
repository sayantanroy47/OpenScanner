// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.AndroidConfig
import app.openscanner.buildlogic.configureAndroidNative
import app.openscanner.buildlogic.namespaceFor
import app.openscanner.buildlogic.prepareLibraryUnitTests

/**
 * A module that builds native code (ADR-0013, M1 task 1.1-21).
 *
 * It is `openscanner.android.library` **plus** the NDK, CMake and the ABIs, so a native module is configured
 * exactly like every other library and only its native parts differ. Applying `com.android.library` here and
 * not delegating to `openscanner.android.library` is deliberate: the two would otherwise have to agree about
 * ordering, and `configureAndroidNative` already calls `configureAndroidLibrary` so the shared policy is
 * applied once.
 *
 * ## What a module supplies
 *
 * `src/main/cpp/CMakeLists.txt`. Nothing else — the NDK version, the CMake version, the ABIs and the
 * `OS_NATIVE_SOURCE` define all come from here, so two native modules cannot disagree about them. A module
 * that needs a different CMake directory passes it to `configureAndroidNative`, which is also why that
 * function takes the directory as a parameter rather than hard-coding the conventional one.
 *
 * ## What a module must not do
 *
 * Ship a prebuilt `.so`. ADR-0013 requires every native library to be built from source in-tree, and no
 * prebuilt native artefact may appear in a release. This plugin cannot enforce that — it cannot tell a
 * `CMakeLists.txt` that downloads a binary from one that compiles sources — so it is stated here and checked
 * where the artefact is (1.1-09's `checkFossClasspath` sees a prebuilt AAR's classes, and
 * `third_party/` is where a from-source dependency lives).
 */
plugins {
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.library")
    // `ktlintCheck` and `ktlintFormat` (1.1-05), on every module rather than on the ones that remember.
    id("openscanner.quality")
}

configureAndroidNative(namespace = namespaceFor(path))

// The host test lane. A native module's JNI surface cannot run on the host — the library is an Android
// `.so` — so its tests that cross into native code are `androidTest`, and this covers everything that
// does not.
prepareLibraryUnitTests()

/** Exposed so a native module can read the pinned version rather than restating it. */
val openscannerNdkVersion: String = AndroidConfig.NDK_VERSION
