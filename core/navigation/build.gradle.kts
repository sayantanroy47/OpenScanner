// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
}

dependencies {
    implementation(platform(libs.compose.bom))
    api(project(":core:model"))
    api(project(":core:designsystem"))
    api(libs.navigation3.runtime)
    api(libs.navigation3.ui)
    // Adaptive scenes (FR-UX-008): list-detail on medium and expanded windows, in the Navigation 3 scene strategy.
    implementation(project(":core:ui"))
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation3)

    // The scene decisions are rendered in Robolectric at a compact and an expanded window (FR-UX-008).
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.lifecycle.viewmodel.navigation3)
    api(libs.androidx.savedstate)
    implementation(libs.kotlinx.serialization.json)
}
