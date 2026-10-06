package app.openscanner.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.gradle.jvm.toolchain.JavaLanguageVersion

/**
 * Android policy shared by every module (docs/IMPLEMENTATION_PLAN.md Â§3.10).
 *
 * AGP 9 compiles Kotlin itself (`android.enableKotlin`), so no module applies
 * `org.jetbrains.kotlin.android` (ARD Â§17).
 */
fun Project.configureAndroidLibrary(namespace: String) {
    applyJavaToolchain()
    extensions.configure<LibraryExtension> {
        this.namespace = namespace
        compileSdk = AndroidConfig.COMPILE_SDK
        resourcePrefix = resourcePrefixFor(path)
        applyCommonPolicy()
        defaultConfig {
            minSdk = AndroidConfig.MIN_SDK
            testOptions.targetSdk = AndroidConfig.TARGET_SDK
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        testOptions {
            unitTests {
                isIncludeAndroidResources = true
                isReturnDefaultValues = true
            }
        }
    }
}

fun Project.configureAndroidApplication(namespace: String) {
    applyJavaToolchain()
    extensions.configure<ApplicationExtension> {
        this.namespace = namespace
        compileSdk = AndroidConfig.COMPILE_SDK
        resourcePrefix = resourcePrefixFor(path)
        applyCommonPolicy()
    }
}

/**
 * Java level, lint policy and packaging exclusions.
 *
 * Lint treats hard-coded strings as errors (FR-UX-010, NFR-I18N-001), and every warning fails the
 * build, which is what the plan's definition of done requires.
 */
/**
 * Pins the Kotlin toolchain for a module.
 *
 * Kotlin's `jvmToolchain` sets both the compiler and the test JVM, which is what keeps the unit
 * tests on a JDK Robolectric supports instead of on the one that happens to run Gradle.
 */
/**
 * The JDK launcher the unit tests run on.
 *
 * `jvmToolchain` pins compilation, but Gradle still runs `Test` on its own JVM unless the task is
 * given a launcher, and Robolectric only works on a JDK it supports.
 */
internal fun Project.applyUnitTestLauncher() {
    val toolchains = extensions.getByType<org.gradle.jvm.toolchain.JavaToolchainService>()
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        javaLauncher.set(
            toolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(ANDROID_JAVA_TOOLCHAIN))
            },
        )
    }
}

internal fun Project.applyJavaToolchain() {
    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension> {
        jvmToolchain(ANDROID_JAVA_TOOLCHAIN)
    }
}

internal fun LibraryExtension.applyCommonPolicy() {
    compileOptions {
        sourceCompatibility = AndroidConfig.JAVA_VERSION
        targetCompatibility = AndroidConfig.JAVA_VERSION
    }
    lint {
        error += "HardcodedText"
        error += "MissingTranslation"
        error += "UnusedResources"
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        checkTestSources = true
    }
    packaging {
        resources {
            excludes += PACKAGING_EXCLUDES
        }
    }
}

internal fun ApplicationExtension.applyCommonPolicy() {
    compileOptions {
        sourceCompatibility = AndroidConfig.JAVA_VERSION
        targetCompatibility = AndroidConfig.JAVA_VERSION
    }
    lint {
        error += "HardcodedText"
        error += "MissingTranslation"
        error += "UnusedResources"
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        checkTestSources = true
    }
    packaging {
        resources {
            excludes += PACKAGING_EXCLUDES
        }
    }
}

private val PACKAGING_EXCLUDES = setOf(
    "/META-INF/{AL2.0,LGPL2.1}",
    "/META-INF/DEPENDENCIES",
    "/META-INF/LICENSE*",
    "/META-INF/NOTICE*",
    "META-INF/*.kotlin_module",
)

/**
 * Every module sets a `resourcePrefix` so resource names cannot clash across hundreds of modules
 * (IMPLEMENTATION_PLAN Â§3.2). `core:designsystem` -> `os_core_designsystem_`.
 */
/**
 * The JDK every Android module and its unit tests compile and run on.
 *
 * Robolectric reaches into `FileDescriptor` internals, which a JDK newer than 21 refuses, so the
 * test JVM is pinned rather than inherited from whatever runs Gradle. Gradle provisions it through
 * the foojay resolver; `build-logic` pins the same version for the same reason.
 */
const val ANDROID_JAVA_TOOLCHAIN: Int = 21

fun resourcePrefixFor(projectPath: String): String =
    projectPath.trimStart(':').replace(':', '_').replace('-', '_').let { "os_${it}_" }

/**
 * `core:designsystem` -> `app.openscanner.core.designsystem`.
 *
 * Path segments that are Java keywords are suffixed with `_` so the package name stays legal
 * (`engine:imaging:native` -> `app.openscanner.engine.imaging.native_`).
 */
fun namespaceFor(projectPath: String): String =
    "app.openscanner." + projectPath.trimStart(':')
        .split(':')
        .joinToString(".") { segment ->
            val cleaned = segment.replace('-', '_').replace('.', '_')
            if (cleaned in JAVA_KEYWORDS) "${cleaned}_" else cleaned
        }

private val JAVA_KEYWORDS = setOf(
    "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
    "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
    "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
    "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
    "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
    "volatile", "while", "true", "false", "null", "var", "record", "sealed", "permits", "yield",
)

/** The version catalog, reachable from precompiled script plugins and convention functions alike. */
val Project.catalog: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/**
 * Adds dependencies from the version catalog by alias. Keeps module build files short and makes the
 * catalog the single place a version lives.
 *
 * Aliases may be written with hyphens (`activity-compose`) or dots (`activity.compose`); both
 * resolve to the same entry, because Gradle publishes a dotted alias for a hyphenated key.
 */
fun Project.catalogDependencies(
    vararg aliases: String,
    configuration: String = "implementation",
) {
    dependencies {
        aliases.forEach { alias ->
            val provider = catalog.findAlias(alias)
                ?: error("Missing library alias '$alias' in libs.versions.toml")
            add(configuration, provider)
        }
    }
}

/** Resolves a catalog entry from a dotted, hyphenated or camelCase alias. */
fun VersionCatalog.findAlias(alias: String): Provider<MinimalExternalModuleDependency>? {
    val candidates = listOf(
        alias,
        alias.replace('-', '.').replace('_', '.'),
        alias.replace('.', '-').replace('_', '-'),
        alias.replace("-", "").replace(".", "").replace("_", ""),
        alias.replace("-", "").replace(".", "").replace("_", "").lowercase(),
    )
    candidates.forEach { candidate ->
        findLibrary(candidate).orElse(null)?.let { return it }
    }
    return null
}

