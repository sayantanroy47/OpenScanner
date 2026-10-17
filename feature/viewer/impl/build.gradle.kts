// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:viewer:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    // The import queue an outside PDF is added to the library through (M3 3.2, FR-VWR-008).
    implementation(project(":core:domain"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    // The reader's contract: documents, pages, tiles, search. The engine's implementation is provided by `app`.
    implementation(project(":engine:pdf:api"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    // The screenshot fixture: `OsScreenshotRule`, `ThemeVariant`, `TestDispatchers`, and the document store fake.
    testImplementation(project(":core:testing"))
    testImplementation(project(":core:database"))
    // `Dispatchers.setMain` for the ViewModel tests: `viewModelScope` runs on `Dispatchers.Main`.
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
