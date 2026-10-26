// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Serialises the automation settings file and the query results; contributes the settings ViewModel to the app's graph.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:applock:api"))
    implementation(project(":core:ui"))
    // R.7: the "another app asks" trigger has its own screens, reached from Automations.
    implementation(project(":core:navigation"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    // The export runs as expedited WorkManager work, so a broadcast receiver is not bound to its time limit.
    implementation(libs.work.runtime)
    // The automation file provider (the copy a reply app is granted) is a FileProvider.
    implementation(libs.androidx.core)
    // The folder picker for the output folder is an Activity Result contract.
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    // The in-memory Trash the key's tests move a key into and back out of (Milestone R, R.2).
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
