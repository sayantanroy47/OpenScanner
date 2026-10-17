// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core)
    // Secrets at rest (FR-SEC-005, ADR-0007). `tink` is the AEAD primitive and the pure-Java test key; `tink-android` makes the
    // Keystore-wrapped keyset the app uses.
    api(libs.tink)
    implementation(libs.tink.android)
}

dependencies {
    testImplementation(libs.kotlinx.coroutines.test)

    // The device lane: the Keystore master key cannot be exercised on the host (ADR-0007), so the claims about it are checked on a device.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
