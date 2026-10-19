// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller, its document action and its ViewModel factory to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    // The "Keep versions" setting this module's section and ViewModel read and write (FR-LIB-012).
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:navigation"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":engine:pdf:api"))
    implementation(libs.kotlinx.serialization.json)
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

    // `@ViewModelKey` and `@Inject` for the ViewModel this module contributes.
    implementation(libs.metrox.viewmodel)

    // The fixtures for the ViewModel, the tool labels and the screenshot tests: `TestDispatchers`, `OsScreenshotRule`, `ThemeVariant`.
    testImplementation(project(":core:testing"))
    // `MemoryDataStore` implements DataStore, which core:datastore keeps as an implementation detail.
    testImplementation(libs.datastore)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
