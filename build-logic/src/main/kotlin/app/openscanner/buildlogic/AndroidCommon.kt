// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.Lint
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * Android policy shared by every module (ADR-0014).
 *
 * AGP 9 compiles Kotlin itself (`android.enableKotlin`), so no module applies
 * `org.jetbrains.kotlin.android` (ARD §17).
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

/**
 * CMake and the NDK for a module that builds native code (ADR-0013, M1 task 1.1-21).
 *
 * ## Why the NDK is pinned rather than left to AGP
 *
 * `28.2.13676358` is the first NDK that emits **16 KB-page-aligned** shared libraries, and Play requires
 * 16 KB alignment. AGP has its own default, which drifts with the AGP version, so a module that relied on it
 * would silently produce a library that fails Play's check after an AGP upgrade. Pinning is what makes the
 * requirement a build input rather than a coincidence.
 *
 * ## `OS_NATIVE_SOURCE` is what `openscanner.native` actually decides
 *
 * The property has existed at the root since before this plugin, with the value unused: `prebuilt` until a
 * phase builds the library from source, then `source`. Passing it through as a CMake define is what gives it
 * meaning — the module's `CMakeLists.txt` branches on it, so the same build file selects a fetched artifact
 * or a from-source build, and **the switch is visible in the build rather than in a comment**.
 *
 * No prebuilt native artefact may ship in a release (ADR-0013), so `source` is the intended end state and
 * `prebuilt` is a development convenience. That is stated here rather than enforced, because enforcing it
 * would mean guessing which phase has finished building what.
 *
 * ## The ABIs, and why there are three
 *
 * `arm64-v8a` and `armeabi-v7a` are the phones; `x86_64` exists so the emulator lane can run the same code
 * the device does. The plan's own acceptance test for 1.1-21 is an emulator round trip, which is impossible
 * without `x86_64` — that is the whole reason it is in the list rather than an afterthought.
 */
fun Project.configureAndroidNative(namespace: String, cmakeDir: String = "src/main/cpp") {
    configureAndroidLibrary(namespace)
    extensions.configure<LibraryExtension> {
        ndkVersion = AndroidConfig.NDK_VERSION
        defaultConfig {
            externalNativeBuild {
                cmake {
                    arguments += listOf(
                        "-DOS_NATIVE_SOURCE=${nativeMode()}",
                        // The repository root, so a native module can reach `third_party/` without counting
                        // `../` levels — the first version of the codec's CMakeLists guessed four where five
                        // were needed, and CMake's error names the path rather than the mistake.
                        "-DOS_REPO_ROOT=${rootDir.invariantSeparatorsPath}",
                    )
                }
            }
            ndk {
                // `openscanner.devAbi` (a local build for one device, see the application convention) compiles the C++
                // for that ABI only: three CMake builds per native module were most of a clean debug build.
                val devAbi = providers.gradleProperty("openscanner.devAbi").orNull
                abiFilters += if (devAbi != null) listOf(devAbi) else AndroidConfig.NATIVE_ABIS
            }
        }
        externalNativeBuild {
            cmake {
                path = file("$cmakeDir/CMakeLists.txt")
                version = AndroidConfig.CMAKE_VERSION
            }
        }
    }
}

/**
 * The `openscanner.native` mode — `prebuilt` or `source`.
 *
 * **A string, not a boolean, and that was a real bug rather than a style choice.** The first version passed
 * `-DOS_NATIVE_SOURCE=${nativeSourceEnabled()}`, which renders as `-DOS_NATIVE_SOURCE=false` — a *boolean*
 * where CMake and C expect the mode's name. The emulator test caught it: `nativeBuildKind` returned
 * `"false"`, which is neither `prebuilt` nor `source`, so a `CMakeLists.txt` branch like
 * `if(OS_NATIVE_SOURCE STREQUAL "prebuilt")` would silently take the wrong path — in a release build, with
 * no error.
 *
 * That is exactly what the acceptance test was for, and it is worth noting which half caught it: not the
 * round trip, which passed, but the test that asks the *library* how it was built rather than trusting the
 * Gradle file.
 *
 * The value is read through `providers` so a `prebuilt` run and a `source` run are different build inputs
 * the configuration cache tracks — they produce different native code, and a task cached on neither would
 * serve one for the other.
 */
private fun Project.nativeMode(): String =
    providers.gradleProperty("openscanner.native").orElse("prebuilt").get()

fun Project.configureAndroidApplication(namespace: String) {
    applyJavaToolchain()
    extensions.configure<ApplicationExtension> {
        this.namespace = namespace
        compileSdk = AndroidConfig.COMPILE_SDK
        // No `resourcePrefix`: lint's `ResourceName` check treats a declared prefix as binding, and
        // an application legitimately owns names that are not module-scoped — the launcher icon,
        // `Theme.OpenScanner` and the app's own string table. Library modules still declare one, which
        // is where a clash between hundreds of modules is actually possible (ADR-0014).
        applyCommonPolicy()
    }
}

/**
 * Java level, lint policy and packaging exclusions.
 *
 * Lint treats hard-coded strings as errors (FR-UX-010, NFR-I18N-001), and every warning fails the
 * build, which is what the plan's definition of done requires.
 *
 * AGP 9's `CommonExtension` is an untyped marker interface and no longer carries these members, so
 * an application and a library each get a two-line overload that delegates to one body. The policy
 * itself still exists once, which is what keeps an app and a module from drifting apart.
 */
internal fun ApplicationExtension.applyCommonPolicy() {
    compileOptions {
        sourceCompatibility = AndroidConfig.JAVA_VERSION
        targetCompatibility = AndroidConfig.JAVA_VERSION
    }
    lint { applyCommonLintPolicy() }
    packaging {
        resources {
            excludes += PACKAGING_EXCLUDES
        }
    }
}

internal fun LibraryExtension.applyCommonPolicy() {
    compileOptions {
        sourceCompatibility = AndroidConfig.JAVA_VERSION
        targetCompatibility = AndroidConfig.JAVA_VERSION
    }
    lint { applyCommonLintPolicy() }
    packaging {
        resources {
            excludes += PACKAGING_EXCLUDES
        }
    }
}

/**
 * The lint policy itself, applied by [applyCommonPolicy].
 *
 * The disabled checks are decisions rather than tolerated warnings, which is why they are turned off here with a reason
 * instead of at each site that reports them:
 *
 * - `AndroidGradlePluginVersion` and `NewerVersionAvailable` fire on the mere existence of a newer
 *   release. `gradle/libs.versions.toml` is the one place a version lives and every re-pin is reviewed
 *   (ARD §17.1), so a new release on Google Maven is not by itself a reason to move; Renovate proposes
 *   the update and a person decides.
 * - `GradleDependency` is the same notice as `NewerVersionAvailable` for the catalog's androidx entries, and gets the same answer.
 * - `UsableSpace` asks for `StorageManager.getAllocatableBytes`, which counts cache the system could clear. Every site here is a
 *   cheap check before a write that reports a full disk itself, and several measure a folder (a backup's staging, a pack's store)
 *   that `getAllocatableBytes` cannot name: it takes a volume UUID, not a path. A check that is a little too strict is the safe side.
 * - `OldTargetApi` is the deliberate gap between [AndroidConfig.COMPILE_SDK], which is the newest
 *   platform an app may compile against, and [AndroidConfig.TARGET_SDK], which stays on the newest
 *   *stable* platform: targeting a preview changes runtime behaviour the app has not been tested on.
 *
 * Everything else stays on, and the checks the plan names as errors stay errors.
 */
private fun Lint.applyCommonLintPolicy() {
    error += "HardcodedText"
    error += "MissingTranslation"
    error += "UnusedResources"
    warningsAsErrors = true
    abortOnError = true
    checkDependencies = true
    checkTestSources = true
    disable += "AndroidGradlePluginVersion"
    disable += "NewerVersionAvailable"
    disable += "OldTargetApi"
    disable += "GradleDependency"
    disable += "UsableSpace"
}

/**
 * The JDK every module and every test compiles and runs on (D1).
 *
 * Gradle itself runs on this JDK; no separate launcher is provisioned and no JDK is downloaded,
 * because the toolchain is the one that runs the build. Robolectric needs the `--add-opens` flags
 * [applyUnitTestLauncher] sets, not an older JDK (see `openscanner.android.library`).
 */
const val JDK_TOOLCHAIN: Int = 24

/**
 * Pins the Kotlin toolchain and the JVM target for an Android module.
 *
 * `jvmToolchain` sets both the compiler and the test JVM. The bytecode target is stated separately
 * because Android compiles against Java 17 APIs even when the JDK building it is 24.
 *
 * The Android and JVM extensions are handled by two functions rather than one generic one because
 * `compilerOptions` moved off the common base type in Kotlin 2.4; a shared `KotlinBaseExtension`
 * receiver no longer resolves it.
 */
internal fun Project.applyJavaToolchain() {
    extensions.configure<KotlinAndroidProjectExtension> {
        jvmToolchain(JDK_TOOLCHAIN)
        compilerOptions {
            jvmTarget.set(AndroidConfig.JVM_TARGET)
        }
    }
}

/** The same pin for a pure-Kotlin module; see [applyJavaToolchain]. */
internal fun Project.applyJvmToolchain() {
    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(JDK_TOOLCHAIN)
        compilerOptions {
            jvmTarget.set(AndroidConfig.JVM_TARGET)
        }
    }
}

/**
 * The JDK launcher the unit tests run on, plus the module opens Robolectric needs.
 *
 * `jvmToolchain` pins compilation, but Gradle still runs `Test` on its own JVM unless the task is
 * given a launcher. Both are set here so a module cannot get one without the other.
 *
 * The argument list is *set* rather than appended: several convention plugins configure the same
 * `Test` task, and appending would put every flag on the command line more than once.
 *
 * Robolectric 4.17 reflects into `java.io.FileDescriptor` (DEFERRALS §4) and into the text, time and
 * resource internals listed below. On JDK 24 those packages are strongly encapsulated, so each one
 * is opened to the unnamed module rather than pinning the build to a JDK the plan retired.
 */
internal fun Project.applyUnitTestLauncher() {
    val toolchains = extensions.getByType<JavaToolchainService>()
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        javaLauncher.set(
            toolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(JDK_TOOLCHAIN))
            },
        )
        maxHeapSize = "2g"
        limitConcurrentTestJvms(this)
        setJvmArgs(ROBOLECTRIC_JVM_ARGS)
        // A failing test names itself in the console without opening an HTML report, which matters for
        // the screenshot lane where the useful output is one line per differing variant.
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

/**
 * Everything the host test lane needs, in one call for a module build file.
 *
 * An Android module's tests run on [TestDispatchers] from `core:testing` and are screenshot-tested
 * through Roborazzi, so both come from one place. The resources flag is on because Robolectric
 * resolves the app's own `R` class rather than the framework's.
 */
fun Project.prepareUnitTests() {
    applyUnitTestLauncher()
    extensions.configure<ApplicationExtension> {
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    addHostTestDependencies()
}

/**
 * The same, for a library module.
 *
 * AGP exposes the unit-test options on the library extension and on the application extension, and
 * on nothing the two share, so there are two entry points even though the body is identical.
 */
fun Project.prepareLibraryUnitTests() {
    applyUnitTestLauncher()
    extensions.configure<LibraryExtension> {
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    addHostTestDependencies()
}

private fun Project.addHostTestDependencies() {
    dependencies {
        HOST_TEST_ALIASES.forEach { alias ->
            add("testImplementation", catalog.findAlias(alias) ?: error("Missing alias '$alias'"))
        }
    }
    // Robolectric 4.17 needs conscrypt-openjdk-uber on the classpath (its injector names OpenSSLProvider), so the artifact stays. The
    // switch that matters is the sandbox's: see ROBOLECTRIC_JVM_ARGS, which turns Robolectric's Conscrypt installation off.
}

private val HOST_TEST_ALIASES = listOf(
    "junit",
    "kotlin.test",
    "kotlinx.coroutines.test",
    "truth",
    "turbine",
    "robolectric",
    "roborazzi",
    "roborazzi.compose",
    "roborazzi.junit.rule",
    "androidx.test.core",
)

/**
 * The module opens and exports Robolectric's environment needs on JDK 24.
 *
 * Each line names a package Robolectric actually reaches into during sandbox setup or during a
 * shadowed call: file descriptors, the text codecs, the default time zone and locale, resource
 * bundles, and the JVM's own instrumentation hooks. ANTLR and ASM, which Robolectric drives, need the
 * last two.
 *
 * ## `--add-exports`, and why it is a different flag from the rest
 *
 * **An `--add-opens` on a package does not grant access to it.** `opens` covers reflective *deep*
 * access to members of a class the caller can already reach; `exports` is what lets the caller name the
 * class at all. So a line below that opens `java.base/java.io` does nothing for
 * `jdk.internal.access.SharedSecrets`, which is a different package.
 *
 * That gap cost a debugging round in 1.1-24 and is worth the paragraph. `AndroidInterceptors
 * $FileDescriptorInterceptor` calls `SharedSecrets.getJavaIOFileDescriptorAccess()` to renumber a file
 * descriptor, and without the export it fails with:
 *
 * ```
 * IllegalAccessException: class AndroidInterceptors$FileDescriptorInterceptor cannot access class
 * jdk.internal.access.SharedSecrets (in module java.base) because module java.base does not export
 * jdk.internal.access to unnamed module
 * ```
 *
 * It surfaces as `RuntimeException: Failed to interact with raw FileDescriptor internals; perhaps JRE
 * has changed?` — which reads like a JDK-version problem and is actually a missing flag. **It only fires
 * at API 34 and above**, because `AndroidTestEnvironment.setUpApplicationState` reaches
 * `ApplicationSharedMemory.create()` only when the target SDK supports it. Every Robolectric test in
 * this repository before 1.1-24 pinned `@Config(sdk = [O])`, so the whole repository was green while
 * this path was broken: the first test to run at the module's real `compileSdk` hit it immediately.
 */
private val ROBOLECTRIC_JVM_ARGS = listOf(
    "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
    "--add-opens=java.base/java.io=ALL-UNNAMED",
    "--add-opens=java.base/java.lang=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
    "--add-opens=java.base/java.net=ALL-UNNAMED",
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
    "--add-opens=java.base/java.nio.charset=ALL-UNNAMED",
    "--add-opens=java.base/java.security=ALL-UNNAMED",
    "--add-opens=java.base/java.text=ALL-UNNAMED",
    "--add-opens=java.base/java.time=ALL-UNNAMED",
    "--add-opens=java.base/java.util=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
    "--add-opens=java.base/java.util.jar=ALL-UNNAMED",
    "--add-opens=java.base/java.util.regex=ALL-UNNAMED",
    "--add-opens=java.base/java.util.zip=ALL-UNNAMED",
    "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
    "--add-opens=java.base/sun.security.x509=ALL-UNNAMED",
    "-XX:+EnableDynamicAgentLoading",
    "-Dfile.encoding=UTF-8",
    "-Djdk.attach.allowAttachSelf=true",
    // Robolectric installs Conscrypt as a JCA provider in a test JVM once a Robolectric test has run. JDK 24's JarVerifier cannot
    // initialise through Conscrypt's X.509 check, so every later javax.crypto lookup in that JVM (HmacSHA256 for backup keys and PDF
    // owner passwords) fails with ExceptionInInitializerError. Host tests use the JDK's own providers, so Robolectric's Conscrypt
    // installation is off for every test JVM (core:domain PdfPasswordsTest, ProtectionKeyTest).
    "-Drobolectric.conscryptMode=OFF",
)

/**
 * Every module sets a `resourcePrefix` so resource names cannot clash across hundreds of modules
 * (ADR-0014). `core:designsystem` -> `os_core_designsystem_`.
 */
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

private val PACKAGING_EXCLUDES = setOf(
    "/META-INF/{AL2.0,LGPL2.1}",
    "/META-INF/DEPENDENCIES",
    "/META-INF/LICENSE*",
    "/META-INF/NOTICE*",
    "META-INF/*.kotlin_module",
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
