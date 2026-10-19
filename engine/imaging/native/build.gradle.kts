// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    api(project(":engine:imaging:api"))
    implementation(project(":core:common"))
    implementation(project(":engine:imaging:filters"))
    implementation(libs.kotlinx.coroutines.android)
}

dependencies {
    // The device lane: warping is `Canvas` and `Matrix` work, which only the real platform does faithfully.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
