// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.AndroidConfig
import app.openscanner.buildlogic.applyJvmToolchain
import app.openscanner.buildlogic.catalog
import app.openscanner.buildlogic.limitConcurrentTestJvms
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
    // `ktlintCheck` and `ktlintFormat` (1.1-05).
    id("openscanner.quality")
}

/** JDK 24 compiles it and runs its tests; the bytecode stays at Java 17 (D1). */
applyJvmToolchain()

java {
    sourceCompatibility = AndroidConfig.JAVA_VERSION
    targetCompatibility = AndroidConfig.JAVA_VERSION
}

tasks.withType<Test>().configureEach {
    useJUnit()
    maxHeapSize = "2g"
    limitConcurrentTestJvms(this)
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
