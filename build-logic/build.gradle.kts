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
    implementation(libs.android.gradle.plugin)
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.ksp.gradle.plugin)
    implementation(libs.room3.gradle.plugin)
    // Compose compiler + serialization are Kotlin compiler plugins the conventions apply by id.
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${libs.versions.kotlin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-serialization:${libs.versions.kotlin.get()}")
}
