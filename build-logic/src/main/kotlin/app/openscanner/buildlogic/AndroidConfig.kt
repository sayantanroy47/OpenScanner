package app.openscanner.buildlogic

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Shared Android configuration for every module (ARD §17, docs/IMPLEMENTATION_PLAN.md §3.10).
 *
 * SDK levels, Java/Kotlin target and the `foss`/`play` flavor dimension are declared once here and
 * inherited by every module, so a module build file only states what makes it different.
 */
internal object AndroidConfig {
    const val COMPILE_SDK = 37
    const val TARGET_SDK = 36
    const val MIN_SDK = 26

    val JAVA_VERSION = JavaVersion.VERSION_17
    val JVM_TARGET = JvmTarget.JVM_17

    /** ADR-0006: `foss` (no proprietary dependencies) and `play`. */
    const val FLAVOR_DIMENSION = "store"
}

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.version(alias: String): String =
    libs.findVersion(alias).orElseThrow { IllegalStateException("Missing version alias '$alias' in libs.versions.toml") }
        .requiredVersion

/**
 * The Gradle property `openscanner.native` selects which native provider the engines use
 * (IMPLEMENTATION_PLAN §3.7): `prebuilt` for Phases 4–12, `source` from Phase 13.
 */
internal val Project.nativeProvider: String
    get() = (findProperty("openscanner.native") as? String) ?: "prebuilt"

/** Appends a finding to the build's own report, used by the `foss` classpath gate. */
internal fun Project.reportLine(name: String, message: String) {
    logger.lifecycle("[$name] $message")
}
