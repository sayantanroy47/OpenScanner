// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The architecture tests (M1 plan 1.1-06, ADR-0014 and ADR-0015).
 *
 * Konsist reads *source*, not the dependency graph, which is why this module exists next to
 * `checkModuleGraph` rather than replacing it. The two answer different questions:
 *
 * - `checkModuleGraph` (1.1-07) asks what a module *depends on*. It is a Gradle task and it fails a
 *   build before anything is compiled.
 * - This module asks what a module's *code contains* — a colour literal, a `java.net` import, an
 *   `EntryInstaller` nobody registered. None of those are visible in the dependency graph, and all of
 *   them are the kind of mistake that survives review because the file that contains it looks fine.
 *
 * It is a `kotlin-jvm` module whose `test` task runs with the repository root as its working directory,
 * which is how `Konsist.scopeFromProject()` finds every module. Both `test` and `check` are wired to it
 * so there is one obvious command to run.
 */
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    testImplementation("com.lemonappdev:konsist:0.17.3")
}

tasks.named<Test>("test") {
    // The whole point: every other module's `src` is an input to this one.
    workingDir = rootProject.projectDir
    // A `Konsist.scopeFromProject()` sweep reads roughly 200 files and parses them; the default heap
    // and the default timeout are both tight for that.
    maxHeapSize = "2g"
    // Konsist resolves the source path from the working directory, so a build cache entry keyed on the
    // repository root would be reused after a source change it cannot see. Re-running is cheap next to
    // a wrong pass.
    outputs.upToDateWhen { false }
}

tasks.named("check") {
    dependsOn(tasks.named("test"))
}
