// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.compose")
    // Contributes its EntryInstaller to the app's graph (1.1-19).
    id("openscanner.metro")
}

// The address the About row and the licence notices point to for this build (A11c-020). A release sets the gradle property
// openscanner.sourceUrl to the page that carries that build's source archive; unset, it is the repository's own address.
val sourceUrl = (project.findProperty("openscanner.sourceUrl") as? String)?.takeIf { it.isNotBlank() }
    ?: "https://github.com/sayantanroy47/OpenScanner"

android {
    // Library modules have resource values off by default; this one writes the source address as a string resource.
    buildFeatures {
        resValues = true
    }
    defaultConfig {
        resValue("string", "os_feature_settings_impl_source_url", sourceUrl)
    }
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
