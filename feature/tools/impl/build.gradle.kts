// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes the Tools hub's EntryInstaller and the tool descriptors to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:navigation"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core)

    // `@ViewModelKey` and `@Inject` for the ViewModel this module contributes (1.1-19 step 5).
    implementation(libs.metrox.viewmodel)

    // Fixtures for the ViewModel, catalog and screenshot tests: `TestDispatchers`, `OsScreenshotRule`, `ThemeVariant`.
    testImplementation(project(":core:testing"))
    testImplementation(project(":core:database"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
