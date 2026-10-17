// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller, its tool descriptor and its ViewModels to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:database"))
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

    // `@ViewModelKey` and `@Inject` for the ViewModels this module contributes.
    implementation(libs.metrox.viewmodel)

    // The fixtures for the ViewModel and screenshot tests: `TestDispatchers`, `OsScreenshotRule`, `ThemeVariant`. The DAO fake
    // implements `RecipeDao`, so the database module is on the test classpath too.
    testImplementation(project(":core:testing"))
    testImplementation(project(":core:database"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
