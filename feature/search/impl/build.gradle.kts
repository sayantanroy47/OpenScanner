// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:search:api"))
    implementation(project(":feature:document:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:datastore"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    // The test fakes the DAO rather than the HTTP-less provider, so it needs the DAO's own types. They
    // are an implementation dependency of the module, so a test does not inherit them for free.
    testImplementation(project(":core:database"))
    // The screenshot fixture (1.1-11): `OsScreenshotRule`, `ThemeVariant`, `TestDispatchers`.
    testImplementation(project(":core:testing"))
    // `Dispatchers.setMain`, because this is the only screenshot test that drives a ViewModel action *after*
    // composition — and `viewModelScope` runs on `Dispatchers.Main`, which the lane does not provide. Without
    // it the search never ran and `search_results` pinned the prompt state (found in 1.2-07).
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
