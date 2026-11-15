// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    buildFeatures { buildConfig = true }
}

dependencies {
    api(project(":core:model"))
    api(project(":core:datastore"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // The DataStore the store is tested against (core:datastore keeps it an implementation detail).
    testImplementation(libs.datastore)
}
