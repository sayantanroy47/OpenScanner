// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
}

dependencies {
    implementation(platform(libs.compose.bom))
    api(project(":core:model"))
    api(project(":core:designsystem"))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.coil.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.androidx.core)
    // The CompositionLocal that carries the graph's ViewModel factory to every screen, so a screen can
    // have its ViewModel injected without depending on `app`, which owns the graph (1.1-19 step 5).
    api(libs.metrox.viewmodel.compose)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
