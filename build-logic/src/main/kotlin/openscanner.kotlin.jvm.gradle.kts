import app.openscanner.buildlogic.AndroidConfig
import app.openscanner.buildlogic.catalog
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

java {
    sourceCompatibility = AndroidConfig.JAVA_VERSION
    targetCompatibility = AndroidConfig.JAVA_VERSION
}

tasks.withType<Test>().configureEach {
    useJUnit()
    maxHeapSize = "2g"
}

/**
 * Pure Kotlin/JVM module: engine APIs and their fakes, plus `core:model` and `core:common`.
 * No Android dependencies, so it runs in plain JVM tests (ARD §5.2 rule 2).
 */
dependencies {
    "testImplementation"(catalog.findLibrary("junit").get())
    "testImplementation"(catalog.findLibrary("kotlin-test").get())
    "testImplementation"(catalog.findLibrary("kotlinx-coroutines-test").get())
    "testImplementation"(catalog.findLibrary("truth").get())
}
