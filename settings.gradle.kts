pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // JDK auto-provisioning (IMPLEMENTATION_PLAN §3.10: JDK 17 toolchain for every module).
    // Gradle downloads the pinned toolchain into $GRADLE_USER_HOME/jdks on first use.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
    // `gradle/libs.versions.toml` is picked up as the `libs` catalog automatically.
}

rootProject.name = "OpenScanner"

// ---------------------------------------------------------------------------------------------
// build-logic: convention plugins shared by every module (ARD §17, IMPLEMENTATION_PLAN §3.10).
// ---------------------------------------------------------------------------------------------
includeBuild("build-logic")

// ---------------------------------------------------------------------------------------------
// Module auto-discovery (IMPLEMENTATION_PLAN §3.2).
//
// Every folder under core/, engine/, feature/, capture/ that contains a build.gradle.kts is a
// Gradle module, named after its path with ':' separators. Adding a feature therefore needs no
// edit to this file: `scripts/new-module` drops the folder in and it is picked up.
// ---------------------------------------------------------------------------------------------
val moduleRoots = listOf("core", "engine", "feature", "capture", "destinations")

fun registerModules(rootName: String) {
    val rootDirectory = file(rootName)
    if (!rootDirectory.isDirectory) return
    rootDirectory.walkTopDown()
        .onEnter { it.name != "build" && it.name != "src" && it.name != "schemas" }
        .filter { it.isFile && it.name == "build.gradle.kts" }
        .forEach { buildFile ->
            val rel = buildFile.parentFile.relativeTo(rootProject.projectDir).invariantSeparatorsPath
            if (rel.startsWith("$rootName/")) include(":" + rel.replace('/', ':'))
        }
}

moduleRoots.forEach(::registerModules)

// Standalone modules.
listOf("app", "benchmarks", "baselineprofile").forEach { name ->
    if (file("$name/build.gradle.kts").isFile) include(":$name")
}
