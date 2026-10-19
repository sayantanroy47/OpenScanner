// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
    // Contributes nothing to the graph by itself; the app's graph reads the read service and the index through the host interfaces.
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:applock:api"))
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
    // AppSearch (M7 7.5, FR-INT-006): the Jetpack API, and the platform storage that serves API 31 and later.
    implementation(libs.androidx.appsearch)
    implementation(libs.androidx.appsearch.platform.storage)
}
