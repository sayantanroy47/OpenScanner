// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.kotlinx.coroutines.test)

    // The device lane: the signing key lives in the Android Keystore, which no host test can stand in for, so what is promised
    // of it (that it signs, and that it cannot be exported) is checked on a device.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
