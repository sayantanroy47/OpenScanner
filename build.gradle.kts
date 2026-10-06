// Root build file. All real configuration lives in build-logic convention plugins
// (docs/IMPLEMENTATION_PLAN.md §3.10); this file only sets build-wide switches and applies the
// build-wide quality plugins.

plugins {
    alias(libs.plugins.dependencyanalysis)
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room3) apply false
    alias(libs.plugins.metro) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}

// `openscanner.native = prebuilt | source` (IMPLEMENTATION_PLAN §3.7). Phases 4–12 use prebuilt
// artifacts; Phase 13 flips the default to `source` for release builds.
val nativeProvider = providers.gradleProperty("openscanner.native").orElse("prebuilt")
extra["openscanner.native"] = nativeProvider.get()

// ---------------------------------------------------------------------------------------------
// Auto-wiring (IMPLEMENTATION_PLAN §3.2): `app` depends on every feature impl and plug-in module.
// The list is computed once, here, from the module set that settings.gradle.kts discovered, so
// adding a feature needs no edit to app/build.gradle.kts.
// ---------------------------------------------------------------------------------------------
extra["openscanner.autoWiredModules"] = project.allprojects
    .map { it.path }
    .filter { path ->
        (path.startsWith(":feature:") && path.endsWith(":impl")) || path.startsWith(":capture:")
    }
    .sorted()

// ---------------------------------------------------------------------------------------------
// Module taxonomy (IMPLEMENTATION_PLAN §3.2) — the shape of the whole build, declared as data so
// the Konsist architecture tests and the module generator read one source of truth.
// ---------------------------------------------------------------------------------------------
extra["openscanner.moduleTaxonomy"] = mapOf(
    "app" to setOf("core", "feature", "engine", "capture"),
    "core" to setOf("core"),
    "feature" to setOf("core", "engine", "feature-api"),
    "capture" to setOf("feature-api", "engine", "core-ui"),
    "engine" to setOf("core-model", "core-common"),
)

dependencyAnalysis {
    issues {
        all {
            onUnusedDependencies { severity("fail") }
            onUsedTransitiveDependencies { severity("warn") }
            onIncorrectConfiguration { severity("fail") }
            onUnusedAnnotationProcessors { severity("fail") }
            onRedundantPlugins { severity("fail") }
        }
    }
}
