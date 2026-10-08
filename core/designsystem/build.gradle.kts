// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
}

dependencies {
    api(project(":core:model"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.compose.material3)
    api(libs.compose.runtime)
    api(libs.compose.ui.graphics)
    api(libs.compose.animation)
    api(libs.compose.material.icons.core)
    api(libs.graphics.shapes)
    // Haze is on the API surface: GlassState is HazeState, and signatures must be nameable by callers.
    api(libs.haze.blur)
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.lifecycle.runtime.compose)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    // **`core:testing` cannot be used here**, because it depends on this module and a test dependency would
    // invert the module graph — `checkModuleGraph` refuses it. So the Compose test rule and its Robolectric
    // host are declared directly, and this module's tests own their own fixtures.
    //
    // `ui-test-junit4` comes through the BOM rather than the catalog, for the reason `app`'s build file gives:
    // a version stated here that the debug runtime classpath resolves elsewhere fails configuration outright.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
