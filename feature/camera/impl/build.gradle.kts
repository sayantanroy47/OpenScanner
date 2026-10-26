// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:camera:api"))
    implementation(project(":feature:editor:api"))
    implementation(project(":feature:onboarding:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    implementation(project(":core:presets"))
    // `SettingsStoreFactory` and `ScanningSettings`: this module contributes the Settings → Scanning section
    // (1.2-07), and the schema lives in `core:datastore` so the capture pipeline can read it without depending
    // on a feature module.
    implementation(project(":core:datastore"))
    implementation(project(":engine:barcode:api"))
    implementation(project(":engine:imaging:api"))
    implementation(project(":engine:imaging:native"))
    implementation(project(":engine:ocr:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core)
    implementation(libs.androidx.exifinterface)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)

    // The screenshot lane's fixtures (1.1-11). The camera chrome is photographed through a fake
    // `CameraFacade` and a `ConfigOnlyCaptureMode` defined in the test itself — **not** through
    // `capture:document`, which `checkModuleGraph` correctly refuses: a `feature-impl` may not depend on a
    // `capture` module, and a test dependency is still a dependency (ADR-0014). The chrome only needs *a*
    // mode to render, so reaching for a real one would have coupled this test to a module that must stay
    // pluggable.
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
