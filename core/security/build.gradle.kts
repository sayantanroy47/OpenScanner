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
}

dependencies {
    testImplementation(libs.kotlinx.coroutines.test)
}
