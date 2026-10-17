// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

dependencies {
    implementation(project(":feature:settings:api"))
    implementation(project(":core:ui"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:datastore"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:navigation"))
    implementation(project(":core:security"))
    implementation(project(":core:presets"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.work.runtime)

    // The screenshot fixture (1.1-11): `OsScreenshotRule`, `ThemeVariant`, `TestDispatchers`. Test-only,
    // so it never reaches a shipped classpath, and the Konsist layering rule keeps it that way.
    testImplementation(project(":core:testing"))

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
