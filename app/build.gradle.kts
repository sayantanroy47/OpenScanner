// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.catalogDependencies
import app.openscanner.buildlogic.prepareUnitTests

plugins {
    id("openscanner.android.application")
}

android {
    buildFeatures {
        compose = true
        buildConfig = true
    }

    defaultConfig {
        // The Scan orb is the v1.0 entry point; the launcher shortcut (FR-CAP-001) is v1.1.
        manifestPlaceholders["appName"] = "OpenScanner"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

// Robolectric's own runtime and resources, and the `--add-opens` set JDK 24 needs for them (1.1-02).
prepareUnitTests()

dependencies {
    // Core and engine modules are the fixed foundation. Features and plug-ins are discovered
    // automatically (ADR-0014), so a new feature module needs no edit here.
    listOf(
        ":core:model", ":core:common", ":core:navigation", ":core:flags",
        ":core:designsystem", ":core:ui", ":core:datastore", ":core:database",
        ":core:data", ":core:domain", ":core:security", ":core:presets",
        ":engine:pdf:api", ":engine:pdf:mupdf",
        ":engine:imaging:api", ":engine:imaging:native",
        ":engine:ocr:api", ":engine:ocr:paddle",
        // The camera contract, so the shell can build the mode registry and the launcher.
        ":feature:camera:api",
    ).forEach { implementation(project(it)) }
    // The navigation core re-exports Navigation 3 types (NavBackStack, NavKey) the shell names.
    api(project(":core:navigation"))

    val autoWired = rootProject.extra["openscanner.autoWiredModules"] as List<*>
    autoWired.mapNotNull { it?.toString() }.forEach { implementation(project(it)) }

    // Test fixtures are `testImplementation` only: nothing under `src/main` may reach `core:testing`
    // (1.1-04), so the dependency cannot leak into a shipped artifact.
    testImplementation(project(":core:testing"))
}

catalogDependencies(
    "compose.ui",
    "compose.ui.graphics",
    "compose.foundation",
    "compose.runtime",
    "compose.animation",
    "compose.material3",
    "compose.material.icons.core",
    "compose.ui.tooling.preview",
    "androidx.activity.compose",
    "androidx.core",
    "androidx.splashscreen",
    "androidx.profileinstaller",
    "androidx.jankstats",
    "navigation3.runtime",
    "navigation3.ui",
    "lifecycle.viewmodel.navigation3",
    "lifecycle.runtime.compose",
    "lifecycle.viewmodel.compose",
    "kotlinx.coroutines.android",
    "kotlinx.serialization.json",
    "datastore",
    "work.runtime",
    "coil.compose",
    "coil.core",
)

dependencies {
    implementation(platform(libs.compose.bom))
    // Compose's test artifacts are versioned by the BOM, not by the catalog, so every configuration
    // that compiles against them has to see the same platform or the artifact resolves with no
    // version at all.
    testImplementation(platform(libs.compose.bom))
    androidTestImplementation(platform(libs.compose.bom))
}

catalogDependencies(
    "compose.ui.tooling",
    "compose.ui.test.manifest",
    configuration = "debugImplementation",
)

catalogDependencies(
    "junit",
    "kotlin.test",
    "kotlinx.coroutines.test",
    "truth",
    "turbine",
    "mockk",
    "work.testing",
    "roborazzi.junit.rule",
    "compose.ui.test.junit4",
    configuration = "testImplementation",
)

// The instrumentation lane (1.1-13).
//
// Only the artifacts `check` and the app's own `androidTest` sources need are named, and no version
// is pinned for any of them. AGP keeps the `test` configuration consistent with `test`'s own
// runtime classpath, so a version stated here that the debug runtime classpath resolves elsewhere
// fails configuration outright. The versions come from the catalog entries that the app's other
// dependencies already resolve to, which is the only set that can be consistent.
catalogDependencies(
    "androidx.test.runner",
    "androidx.test.ext.junit",
    "androidx.espresso.core",
    "compose.ui.test.junit4",
    configuration = "androidTestImplementation",
)
