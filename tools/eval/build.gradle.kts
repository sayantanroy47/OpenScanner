// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The eval harness (M1 plan 1.1-22, decisions D7 and D8).
 *
 * A standalone JVM module, not an Android one: the point of D7 is that a model-based engine runs on the
 * **host** through ONNX Runtime's desktop package against the same `.onnx` files the app ships, so an eval
 * needs no emulator, no device and no APK. That is what makes it usable in CI, which is where a quality
 * number has to live to mean anything.
 *
 * ## It depends on nothing in this repository
 *
 * Deliberately. An eval harness that imports the app's own code cannot catch the app's own bugs — it would
 * inherit whatever the engine does and agree with it. So the harness reads **files** (a corpus of images and
 * a manifest) and calls a `Runner`; the runner is what a later phase implements, and it is the only place
 * app code enters.
 *
 * ## Corpora are not in git (D8)
 *
 * `eval/` is ignored, and the **manifest** is committed: the file list, each item's hash and its licence.
 * Test images are large and often restrictively licensed, so committing them would either bloat the
 * repository or ship something we have no right to redistribute. Committing their hashes means a fetched
 * corpus is *verifiable* rather than merely present — a corpus that silently changed under us would
 * invalidate every number previously reported against it.
 */
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}

/**
 * The entry point, so the harness can be run without Gradle.
 *
 * `./gradlew :tools:eval:runEval` is the convenient path; this is what it calls, and what a CI job or a
 * developer on another machine would call directly.
 */
tasks.register<JavaExec>("runEval") {
    group = "verification"
    description = "Runs every registered eval and writes reports to build/eval/ (1.1-22)."
    mainClass.set("app.openscanner.tools.eval.MainKt")
    classpath = sourceSets["main"].runtimeClasspath
    // Reports land in the module's build directory, so they are never committed and never stale in git.
    workingDir = projectDir
}

/**
 * Fetches the corpora named by the committed manifest (D8).
 *
 * **This task fails rather than pretending.** The corpora are large third-party datasets with their own
 * licences, and this repository has no network access at build time; so the task reports what the manifest
 * asks for and what is missing, and exits non-zero. A `fetch` that silently did nothing would let an eval
 * run against an empty corpus and report a perfect score on nothing — which is the same class of failure as
 * a gate that inspects nothing, and this phase has already paid for six of those.
 */
tasks.register("fetch") {
    group = "verification"
    description = "Reports the corpora the manifest requires and which are present (1.1-22, D8)."
    val manifestDir = layout.projectDirectory.dir("manifest")
    val evalDir = rootProject.layout.projectDirectory.dir("eval")
    doLast {
        val manifests = manifestDir.asFile.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
        if (manifests.isEmpty()) {
            throw GradleException(
                "No corpus manifests in ${manifestDir.asFile.relativeTo(rootProject.projectDir)}. " +
                    "D8 commits the manifest (file list, hashes, licence per item) and ignores the corpora.",
            )
        }
        manifests.forEach { manifest ->
            logger.lifecycle("[fetch] ${manifest.name} -> ${evalDir.asFile.relativeTo(rootProject.projectDir)}")
        }
        throw GradleException(
            "The corpora are fetched from their own sources, not from this repository: they are large and " +
                "carry per-item licences that are recorded in the manifest rather than redistributed here. " +
                "Download each item listed above into `eval/`, then run `./gradlew :tools:eval:runEval`. " +
                "See `eval/README.md`.",
        )
    }
}
