// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // This module contributes its EntryInstaller, its tool descriptors and its ViewModels to the app's graph (ADR-0014), so Metro must
    // process its annotations here. ADR-0008 keeps the graph itself in `app`.
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:navigation"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    // The recognised text of a page is read through the OCR API's codec and its text helpers (FR-LIB-019).
    implementation(project(":engine:ocr:api"))
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.work.runtime)

    // `@ViewModelKey` and `@Inject` for the ViewModels this module contributes.
    implementation(libs.metrox.viewmodel)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
