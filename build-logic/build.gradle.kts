plugins {
    `kotlin-dsl`
}

group = "app.openscanner.buildlogic"

// The convention-plugin classpath needs a JDK 21 toolchain because some Gradle plugins on it
// (Metro) are compiled for Java 21. Modules configured by these plugins still target Java 17.
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

dependencies {
    implementation(libs.android.gradle.plugin)
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.ksp.gradle.plugin)
    implementation(libs.metro.gradle.plugin)
    implementation(libs.room3.gradle.plugin)
    // Compose compiler + serialization are Kotlin compiler plugins the conventions apply by id.
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${libs.versions.kotlin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-serialization:${libs.versions.kotlin.get()}")
}

