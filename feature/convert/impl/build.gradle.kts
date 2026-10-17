// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller, its tool descriptors and its picker bindings to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:navigation"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":engine:pdf:api"))
    implementation(project(":engine:imaging:api"))
    implementation(project(":engine:flow"))
    // The office formats the PDF to document tool offers, and the file name each is saved under (M5 5.3).
    implementation(project(":engine:office"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)

    // `@ViewModelKey` and `@Inject` for the two ViewModels this module contributes (1.1-19 step 5).
    implementation(libs.metrox.viewmodel)

    // The fixtures for the ViewModel and screenshot tests: `TestDispatchers`, `OsScreenshotRule`, `ThemeVariant`.
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
