// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.catalogDependencies
import app.openscanner.buildlogic.prepareUnitTests
import app.openscanner.buildlogic.registerFossClasspathCheck
import java.util.Properties

plugins {
    id("openscanner.android.application")
    // The dependency graph (1.1-19, ADR-0008). Applied here and nowhere else, because ADR-0008 says the DI
    // root lives in `app`; applying Metro to a feature module would let a second `@DependencyGraph` appear
    // somewhere it does not belong.
    id("openscanner.metro")
    // The licence allowlist (1.1-09). It fails the build on a dependency whose declared licence is not in
    // the list below, which is what keeps NFR-LEGAL-001 true without anyone re-reading it.
    alias(libs.plugins.licensee)
}

android {
    buildFeatures {
        compose = true
        buildConfig = true
    }

    defaultConfig {
        // The version of the model runtime in this build, for the diagnostics screen (M1 1.25-02).
        buildConfigField("String", "ONNX_RUNTIME_VERSION", "\"${libs.versions.onnxruntime.get()}\"")
        // The Scan orb is the v1.0 entry point; the launcher shortcut (FR-CAP-001) is v1.1.
        manifestPlaceholders["appName"] = "OpenScanner"
        // The Drive sign-in redirect (destinations/drive). Set here, not in that module: a library's placeholders are not merged.
        manifestPlaceholders["driveRedirectScheme"] = rootProject.extra["openscanner.driveRedirectScheme"] as String
        // The other sign-in redirects (phase 7.1/7.4), for the same reason.
        listOf("microsoft", "dropbox", "box").forEach { service ->
            manifestPlaceholders["${service}RedirectScheme"] = rootProject.extra["openscanner.${service}RedirectScheme"] as String
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    // Release signing from the local, gitignored `keystore.properties` at the repository root. Without the file the
    // release stays unsigned (CI, a fresh clone), which a phone refuses to install.
    val keystoreProperties = rootProject.file("keystore.properties")
    if (keystoreProperties.exists()) {
        val props = Properties().apply { keystoreProperties.inputStream().use { load(it) } }
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
}

// Robolectric's own runtime and resources, and the `--add-opens` set JDK 24 needs for them (1.1-02).
prepareUnitTests()

dependencies {
    // Core and engine modules are the fixed foundation. Features and plug-ins are discovered
    // automatically (ADR-0014), so a new feature module needs no edit here.
    listOf(
        ":core:model", ":core:common", ":core:navigation", ":core:flags",
        ":core:designsystem", ":core:ui", ":core:datastore", ":core:database",
        ":core:data", ":core:domain", ":core:security", ":core:presets",
        // Managed configuration, work profile and the offline build's policy (M7 7.6).
        ":core:enterprise",
        ":engine:pdf:api", ":engine:pdf:mupdf", ":engine:pdf:isolated",
        ":engine:imaging:api", ":engine:imaging:codec", ":engine:imaging:native", ":engine:imaging:ml",
        ":engine:ml:onnx",
        ":engine:barcode:api", ":engine:barcode:zxing",
        ":engine:ocr:api", ":engine:ocr:paddle", ":engine:ocr:table",
        // The camera contract, so the shell can build the mode registry and the launcher.
        ":feature:camera:api",
        // The app lock's confirmation contract, which the container holds for the signature library (3.4, FR-SIG-002).
        ":feature:applock:api",
        // The destination policy and ids the graph binds for managed configuration and the offline build (M7 7.6).
        ":feature:sendto:api",
    ).forEach { implementation(project(it)) }
    // The navigation core re-exports Navigation 3 types (NavBackStack, NavKey) the shell names.
    api(project(":core:navigation"))

    val autoWired = rootProject.extra["openscanner.autoWiredModules"] as List<*>
    autoWired.mapNotNull { it?.toString() }.forEach { implementation(project(it)) }

    // Test fixtures are `testImplementation` only: nothing under `src/main` may reach `core:testing`
    // (1.1-04), so the dependency cannot leak into a shipped artifact.
    testImplementation(project(":core:testing"))

    // `ViewModelGraph`, which `AppGraph` implements so the compiler generates the ViewModel factory the
    // screens read (1.1-19 step 5).
    implementation(libs.metrox.viewmodel)
}

catalogDependencies(
    "compose.ui",
    "compose.ui.graphics",
    "compose.foundation",
    "compose.runtime",
    "compose.animation",
    "compose.material3",
    "compose.material.icons.core",
    "compose.ui.tooling.preview",
    "androidx.activity.compose",
    "androidx.core",
    "androidx.splashscreen",
    "androidx.profileinstaller",
    "androidx.jankstats",
    "navigation3.runtime",
    "navigation3.ui",
    "lifecycle.viewmodel.navigation3",
    "lifecycle.runtime.compose",
    "lifecycle.viewmodel.compose",
    // The process observer that finishes a connection when the app comes back from the consent browser (FR-SND-006).
    "lifecycle.process",
    "kotlinx.coroutines.android",
    "kotlinx.serialization.json",
    "datastore",
    "work.runtime",
    "coil.compose",
    "coil.core",
)

dependencies {
    // The home-screen widgets (M1 1.13-02): Apache-2.0, and Compose-shaped.
    implementation(libs.glance.appwidget)
    testImplementation(libs.glance.appwidget.testing)
    implementation(platform(libs.compose.bom))
    // Compose's test artifacts are versioned by the BOM, not by the catalog, so every configuration
    // that compiles against them has to see the same platform or the artifact resolves with no
    // version at all.
    testImplementation(platform(libs.compose.bom))
    androidTestImplementation(platform(libs.compose.bom))
}

catalogDependencies(
    "compose.ui.tooling",
    "compose.ui.test.manifest",
    configuration = "debugImplementation",
)

catalogDependencies(
    "junit",
    "kotlin.test",
    "kotlinx.coroutines.test",
    "truth",
    "turbine",
    "mockk",
    "work.testing",
    "roborazzi.junit.rule",
    "compose.ui.test.junit4",
    configuration = "testImplementation",
)

// The instrumentation lane (1.1-13).
//
// Only the artifacts `check` and the app's own `androidTest` sources need are named, and no version
// is pinned for any of them. AGP keeps the `test` configuration consistent with `test`'s own
// runtime classpath, so a version stated here that the debug runtime classpath resolves elsewhere
// fails configuration outright. The versions come from the catalog entries that the app's other
// dependencies already resolve to, which is the only set that can be consistent.
catalogDependencies(
    "androidx.test.runner",
    "androidx.test.ext.junit",
    "androidx.espresso.core",
    "compose.ui.test.junit4",
    configuration = "androidTestImplementation",
)

// The `foss` classpath gate (1.1-09). It lives on `app` because `app` is the only module that resolves a
// complete `foss` runtime classpath: a module's own classpath says nothing about what the shipped APK
// contains, which is what ADR-0006 is about.
registerFossClasspathCheck()

/**
 * The licence allowlist (NFR-LEGAL-001).
 *
 * Only OSI-approved permissive and weak-copyleft licences are listed, plus the two the native engines
 * carry: MPL-2.0 (MuPDF) and Apache-2.0 (OpenCV, ONNX Runtime, zxing-cpp). A GPL or AGPL dependency would
 * fail here — which is correct, because this app is AGPL-3.0-or-later itself and a differently-licensed
 * engine is a licensing decision, not a build detail.
 *
 * The list is deliberately built from *names* rather than URLs. A URL is whatever the publisher put in
 * their POM, and OpenCV's is a GitHub blob link that no allowlist can reasonably predict; a name is the
 * thing a human verifies.
 */
// The software bill of materials (M1 1.26-02): CycloneDX 1.5, from what the licence check already resolved (every Maven artefact
// of the foss release) plus the vendored native libraries and font that Gradle cannot see (`tools/licenses/vendored.json`).
// `./gradlew :app:sbom` writes `app/build/reports/sbom/openscanner-foss-release.cdx.json` and fails if a component has no
// package URL or no licence, so the file is never a list nobody can read.
tasks.register("sbom") {
    group = "release"
    description = "Writes a CycloneDX software bill of materials for the foss release"
    dependsOn("licenseeAndroidFossRelease")
    val artifacts = layout.buildDirectory.file("reports/licensee/androidFossRelease/artifacts.json")
    val vendored = rootProject.layout.projectDirectory.file("tools/licenses/vendored.json")
    val output = layout.buildDirectory.file("reports/sbom/openscanner-foss-release.cdx.json")
    // The app's own versionName (set once, in the application convention plugin), so the SBOM cannot name another release.
    val appVersion = checkNotNull(android.defaultConfig.versionName) { "the app has no versionName" }
    inputs.property("appVersion", appVersion)
    inputs.files(artifacts, vendored)
    outputs.file(output)
    doLast {
        fun parse(file: File): List<Map<*, *>> =
            (groovy.json.JsonSlurper().parse(file) as List<*>).filterIsInstance<Map<*, *>>()
        val components = mutableListOf<Map<String, Any>>()
        parse(artifacts.get().asFile).forEach { entry ->
            val group = entry["groupId"].toString()
            val name = entry["artifactId"].toString()
            val version = entry["version"].toString()
            val licences = (entry["spdxLicenses"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                .map { mapOf("license" to mapOf("id" to it["identifier"].toString())) }
            components += mapOf(
                "type" to "library",
                "bom-ref" to "pkg:maven/$group/$name@$version",
                "group" to group,
                "name" to name,
                "version" to version,
                "purl" to "pkg:maven/$group/$name@$version",
                "licenses" to licences,
            )
        }
        parse(vendored.asFile).forEach { entry ->
            val name = entry["name"].toString()
            val version = entry["version"].toString()
            val licences = (entry["licences"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                .map { mapOf("license" to mapOf("id" to it["id"].toString())) }
            components += mapOf(
                "type" to "library",
                "bom-ref" to "pkg:generic/$name@$version",
                "name" to name,
                "version" to version,
                "purl" to "pkg:generic/$name@$version",
                "licenses" to licences,
                "externalReferences" to listOf(mapOf("type" to "vcs", "url" to entry["scm"].toString())),
            )
        }
        val missing = components.filter { (it["licenses"] as List<*>).isEmpty() }.map { it["purl"] }
        check(missing.isEmpty()) { "components with no licence: $missing" }
        val bom = mapOf(
            "bomFormat" to "CycloneDX",
            "specVersion" to "1.5",
            "version" to 1,
            "metadata" to mapOf(
                "component" to mapOf(
                    "type" to "application",
                    "name" to "OpenScanner",
                    "version" to appVersion,
                    "licenses" to listOf(mapOf("license" to mapOf("id" to "AGPL-3.0-or-later"))),
                ),
            ),
            "components" to components.sortedBy { it["purl"].toString() },
        )
        val file = output.get().asFile
        file.parentFile.mkdirs()
        file.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(bom)) + "\n")
        println("sbom: ${components.size} components -> ${file.path}")
    }
}

licensee {
    allow("Apache-2.0")
    allow("MIT")
    allow("BSD-2-Clause")
    allow("BSD-3-Clause")
    allow("ISC")
    allow("MPL-2.0")
    allow("EPL-1.0")
    allow("EPL-2.0")
    allow("CC0-1.0")
    allow("Unlicense")
    allow("Zlib")
    // SIL Open Font License 1.1: the bundled typefaces (Mona Sans, Caveat, Dancing Script; recorded in tools/licenses/vendored.json).
    // Listed so a font recorded as OFL-1.1 passes the same gate as the code; no Gradle artefact is OFL today.
    allow("OFL-1.1")

    // A dependency that declares no licence at all is not automatically acceptable: it is a question for a
    // human. Kept as an explicit opt-in so it is a decision recorded in this file rather than a default.
    allowUrl("https://github.com/opencv/opencv/blob/master/LICENSE")
}

// Every release build's R8 mapping, kept per version outside the build directory (M1 1.25-03): a crash report from a release
// carries renamed frames, and this is the file that names them again. `release-mappings/` is ignored by git; the release
// checklist copies it beside the signed APKs.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        // The final mapping as AGP publishes it (after R8 and the Compose mapping merge), so the copy waits for both.
        val mapping = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE)
        val version = variant.outputs.first().versionCode
        val archive = tasks.register<Copy>("archive${name}Mapping") {
            from(mapping)
            into(version.map { rootProject.layout.projectDirectory.dir("release-mappings/${variant.name}/$it").asFile })
        }
        tasks.matching { it.name == "assemble$name" || it.name == "bundle$name" }.configureEach { finalizedBy(archive) }
    }
}
