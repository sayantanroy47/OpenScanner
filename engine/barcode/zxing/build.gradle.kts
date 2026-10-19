// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * Barcodes through zxing-cpp (M1 plan 1.7-07, ADR-0013).
 *
 * The library is vendored under `third_party/zxing-cpp` and built from source with the pinned NDK; the readers only
 * (no writers, so no libzint). One JNI call takes a grey picture and returns every code in it. The pictures it was proven
 * on are made by a *different* encoder (`tools/barcode/make_fixtures.py`), so the decoder is never checked against its
 * own writer.
 */
plugins {
    id("openscanner.android.native")
}

dependencies {
    api(project(":engine:barcode:api"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
}

// The device lane reads the same pictures from the test APK's assets.
