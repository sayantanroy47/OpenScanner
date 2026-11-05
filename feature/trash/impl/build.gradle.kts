// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller and its ViewModel to the app's graph (ADR-0014), as the other feature modules do.
    id("openscanner.metro")
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:navigation"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    // `@ViewModelKey` and `@Inject` for the ViewModel this module contributes to the app's graph.
    implementation(libs.metrox.viewmodel)

    // The in-memory document and trash tables and the test dispatchers: the Trash's view model is checked on the JVM.
    testImplementation(project(":core:testing"))
    testImplementation(project(":core:database"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
