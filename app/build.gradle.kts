import app.openscanner.buildlogic.catalogDependencies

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

dependencies {
    // Core and engine modules are the fixed foundation. Features and plug-ins are discovered
    // automatically (IMPLEMENTATION_PLAN section 3.2), so a new feature module needs no edit here.
    listOf(
        ":core:model", ":core:common", ":core:navigation", ":core:flags",
        ":core:designsystem", ":core:ui", ":core:datastore", ":core:database",
        ":core:data", ":core:domain", ":core:security", ":core:presets", ":core:testing",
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
}

catalogDependencies(
    "compose.ui.tooling",
    "compose.ui.test.manifest",
    configuration = "debugImplementation",
)

catalogDependencies(
    "compose.ui.test.junit4",
    "junit",
    "kotlin.test",
    "kotlinx.coroutines.test",
    "robolectric",
    "roborazzi",
    "roborazzi.compose",
    "roborazzi.junit.rule",
    "androidx.test.core",
    "androidx.test.ext.junit",
    "truth",
    "turbine",
    "mockk",
    "work.testing",
    configuration = "testImplementation",
)

catalogDependencies(
    "androidx.test.runner",
    "androidx.test.ext.junit",
    "androidx.espresso.core",
    configuration = "androidTestImplementation",
)

// TEMPORARY PROBE
gradle.projectsEvaluated {
    val names = extensions.extensionsSchema.elements.map { it.name }
    logger.lifecycle("PROBE-EXTENSIONS: " + names.sorted())
}