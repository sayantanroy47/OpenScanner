// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The page filters, in C++ (M1 plan 1.6-01).
 *
 * White balance, shadow removal, whitening, unsharp masking and lighting-relative binarisation run on an RGBA bitmap in place
 * through the NDK's jnigraphics. They are classical and deterministic, so the preview and the export are the same code.
 */
plugins {
    id("openscanner.android.native")
}

dependencies {
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
}
