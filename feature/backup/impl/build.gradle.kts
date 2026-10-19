// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller, its ViewModels and its library source to the app's graph (ADR-0014).
    id("openscanner.metro")
}

dependencies {
    // Scheduled backups go to any upload destination the build offers (FR-SND-013).
    implementation(project(":feature:sendto:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    // The snapshot is taken from the Room database itself (`VACUUM INTO`), and its schema version is the restore's limit.
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:navigation"))
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    // A staged database is checked and its file paths rebased before it replaces the library, with the same SQLite the app uses.
    implementation(libs.sqlite.bundled)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.work.runtime)

    // `@ViewModelKey` and `@Inject` for the ViewModels this module contributes.
    implementation(libs.metrox.viewmodel)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
