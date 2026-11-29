// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its ViewModels and its settings section to the app's graph (ADR-0008, ADR-0014).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:applock:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
    // `BackHandler` in the lock gate (the back key sends a locked app to the background, not to the screen under it).
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    // The system biometric prompt (FR-SEC-004). It needs a FragmentActivity, and the app's activity is one, so the app module
    // compiles against the fragment classes this exposes (`api`, not `implementation`, for that reason).
    api(libs.androidx.biometric)

    // The screenshot fixture (1.1-11): `OsScreenshotRule`, `ThemeVariant`. Test-only.
    testImplementation(project(":core:testing"))
    // `LockFixture` builds a DataStore over a file in the test's folder, the same way the app's settings stores are built.
    testImplementation(libs.datastore)
    // The settings file is written as JSON by the tests' DataStore, the same serialisation the app uses.
    testImplementation(libs.kotlinx.serialization.json)
    // `SharedPreferences.edit { }` in the plain-text storage test seeds a legacy preference file.
    testImplementation(libs.androidx.core)

    // The device lane: `PlaintextStorageDeviceTest` runs on the owner's phone and is not run in the host build.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.core)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
