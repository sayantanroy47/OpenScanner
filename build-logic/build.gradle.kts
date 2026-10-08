// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    `kotlin-dsl`
}

group = "app.openscanner.buildlogic"

// One JDK for everything (D1): Gradle, the convention plugins, every module and every test run on
// JDK 24. Modules configured by these plugins still emit Java 17 bytecode for Android.
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(24)
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_24
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

dependencies {
    // The module generator is tested (1.1-20). `kotlin-dsl` gives this project a `test` source set but no
    // test framework, and a generator nobody checks is how a scaffold ships that fails the gates of the
    // module it just made — which is exactly what the first version of `newModule` did.
    testImplementation(kotlin("test"))
    testImplementation(gradleTestKit())

    implementation(libs.android.gradle.plugin)
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.ksp.gradle.plugin)
    implementation(libs.room3.gradle.plugin)
    // Compose compiler + serialization are Kotlin compiler plugins the conventions apply by id.
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${libs.versions.kotlin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-serialization:${libs.versions.kotlin.get()}")
    // Roborazzi, so `openscanner.quality` can apply it by id and every module gets `verifyRoborazzi`
    // (1.1-11). A convention plugin can only apply a plugin whose marker is on *this* classpath; the root
    // project's `alias(...) apply false` makes it resolvable to module build scripts, not to this one.
    implementation(libs.roborazzi.plugin)
    // Metro (1.1-19), by coordinate rather than by plugin marker.
    //
    // **Both of the obvious routes fail, and this is the one that works.**
    //
    // - `implementation(libs.metro.gradle.plugin)` — the plugin jar on the classpath — makes `kotlin-dsl`
    //   introspect and *apply* it while generating `plugins {}` accessors, and Metro's plugin needs Kotlin's
    //   `kotlin` extension, which does not exist at that point:
    //   `Extension with name 'kotlin' does not exist. Currently registered extension names: [ext, versionCatalogs]`.
    //   A message about the root project that names neither Metro nor the accessor task. Roborazzi survives
    //   the same treatment only because its plugin has no such requirement.
    // - `alias(libs.plugins.metro) apply false` — the marker — is not resolvable here: build-logic's plugin
    //   repositories do not include the Gradle Plugin Portal, so it fails with
    //   `Plugin [id: 'dev.zacsweers.metro'] was not found in any of the following sources`.
    //
    // So the jar goes on the classpath as a plain dependency, and `openscanner.metro` applies it through
    // `pluginManager` rather than the `plugins {}` block. That is also *why* it applies it reflectively: a
    // type-safe accessor is exactly what cannot be generated for this plugin.
    //
    // The artifact is published as `gradle-plugin`; the marker would have resolved to
    // `dev.zacsweers.metro:dev.zacsweers.metro.gradle.plugin`, which is only on the portal.
    implementation("dev.zacsweers.metro:gradle-plugin:${libs.versions.metro.get()}")
}
