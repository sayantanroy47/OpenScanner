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
    implementation(libs.lifecycle.viewmodel.navigation3)
    api(libs.androidx.savedstate)
    implementation(libs.kotlinx.serialization.json)
}
