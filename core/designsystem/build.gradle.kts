// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
}

dependencies {
    api(project(":core:model"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.compose.material3)
    api(libs.compose.runtime)
    api(libs.compose.ui.graphics)
    api(libs.compose.animation)
    api(libs.compose.material.icons.core)
    api(libs.graphics.shapes)
    // Haze is on the API surface: GlassState is HazeState, and signatures must be nameable by callers.
    api(libs.haze.blur)
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.lifecycle.runtime.compose)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
