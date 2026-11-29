// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskProvider

/**
 * The module graph, as data (ADR-0014).
 *
 * `settings.gradle.kts` auto-discovers every folder under `core/`, `engine/`, `feature/` and `capture/`
 * that has a build file, which is what makes adding a feature a no-edit operation. The cost of that
 * convenience is that nothing stops a module depending on something it should not, and a wrong
 * dependency at this level is the kind that is discovered a year later, in a refactor. This object is
 * the rule set `checkModuleGraph` enforces, written as data so the rule and its message cannot drift.
 */
object ModuleGraph {
    /** Classifies a Gradle project path. Returns null for a project outside the taxonomy. */
    fun kindOf(path: String): String? {
        val segments = path.trimStart(':').split(':')
        return when (segments.firstOrNull()) {
            "app" -> "app"
            "core" -> "core"
            "engine" -> "engine"
            "capture" -> "capture"
            "destinations" -> "destinations"
            "feature" -> if (segments.last() == "api") "feature-api" else "feature-impl"
            else -> null
        }
    }

    /**
     * What each kind may depend on: *a module of kind K may depend only on modules whose kind is in
     * `allowed[K]`*.
     *
     * These five lines encode the app's shape. Each one is a decision, not a default:
     *
     * - `core` may reach `core` and `engine`. It may **not** reach `feature`: a core module that knew
     *   about a screen would make the feature-API seam pointless, and the whole reason `feature/x/api`
     *   exists is so that `core` never has to name a feature type.
     * - `engine` may reach `core` and its own `api` sibling. It may **not** reach `feature`, another
     *   engine family, or `core:data` (see [findingFor]).
     * - `feature-api` is the one kind that may reach both `core` and `engine`: that is where a feature
     *   publishes its route, its capture mode and its launcher, and those types name engine types.
     * - `feature-impl` may reach `core`, `engine` and another feature's `api` — never another
     *   feature's `impl`. That is what keeps two features from quietly becoming one.
     * - `core:testing` may also reach `feature-api` (see [findingFor]); that is the only exception to `core` stopping short.
     * - `capture` is a plug-in point inside `feature:camera`'s world, so it has the same reach as
     *   `feature-api`.
     *
     * `app` is the composition root and may reach everything, which is what ADR-0014 means by
     * auto-wiring: it depends on every `feature:*:impl` and `capture:*` module by path.
     */
    val allowed: Map<String, Set<String>> = mapOf(
        "app" to setOf("core", "engine", "feature-api", "feature-impl", "capture", "destinations"),
        "core" to setOf("core", "engine"),
        "engine" to setOf("core", "engine"),
        "feature-api" to setOf("core", "engine"),
        "feature-impl" to setOf("core", "engine", "feature-api"),
        "capture" to setOf("core", "engine", "feature-api"),
        // A destination is a plug-in point (phase 2.4, ADR-0014): one host `feature:sendto:api` and the core contracts.
        "destinations" to setOf("core", "engine", "feature-api"),
    )

    /** `true` when a module at [from] may depend on a module at [to]. */
    fun permits(from: String, to: String): Boolean {
        val fromKind = kindOf(from) ?: return true
        val toKind = kindOf(to) ?: return true
        return toKind in allowed.getValue(fromKind)
    }

    /**
     * The findings for one dependency edge, or null when the edge is fine.
     *
     * Three rules live here that the kind-based taxonomy cannot express, each stated on its own so a
     * failure message can say *why* rather than only *what*:
     *
     * - **An engine may not reach `core:data`.** That would invert the design (ARD §5.2 rule 2: an
     *   engine is pure, and the app decides what is persisted).
     * - **An engine may implement its own family's `api`.** `engine:pdf:mupdf` implements
     *   `engine:pdf:api`'s `PdfExporter`; `engine:imaging:native` implements
     *   `engine:imaging:api`'s `DocumentDetector`. That is the seam working as designed.
     * - **One engine family may depend on another only in the declared direction** (see
     *   [ENGINE_FAMILY_ORDER]), which is what stops two engines becoming one and what stops a cycle
     *   between them.
     */
    fun findingFor(from: String, to: String): String? {
        val fromKind = kindOf(from) ?: return null
        val toKind = kindOf(to) ?: return null
        return when {
            // The shared test fixtures name a feature's contract types (`FakeCaptureContext` implements
            // `CaptureContext`). It is test-only - Konsist holds the line that nothing in a `src/main` depends on
            // it - so this is the one place `core` may reach a feature api, and only an api, never an impl.
            from == ":core:testing" && toKind == "feature-api" -> null
            fromKind == "engine" && to == ":core:data" ->
                "$from is an engine and must not depend on $to; an engine is pure, and the app decides what is stored"
            fromKind == "engine" && toKind == "engine" && crossFamilyAllowed(from, to) == null ->
                "$from must not depend on $to; ${
                    crossFamilyAllowed(to, from)
                        ?.let { "$to already depends on $from, so this edge would close a cycle" }
                        ?: "an engine may implement its own api sibling and depend on a lower engine family"
                }"
            !permits(from, to) ->
                "$from ($fromKind) must not depend on $to ($toKind)"
            else -> null
        }
    }

    /**
     * The engine families, lowest first. A higher family may depend on a lower one and never the
     * reverse.
     *
     * This is a *dependency order*, not a quality ranking, and it is written down because the
     * alternative — forbidding every cross-family edge — is wrong: the PDF engine's text layer
     * converts OCR output into positioned words, so `engine:pdf:api` must reach `engine:ocr:api`. The
     * order records that decision and simultaneously makes a cycle between two engines impossible.
     */
    val ENGINE_FAMILY_ORDER: List<String> = listOf("ocr", "imaging", "pdf")

    /**
     * `true` when `from` may depend on `to`, ignoring the connection direction:
     * same family, or a lower family in [ENGINE_FAMILY_ORDER].
     */
    private fun crossFamilyAllowed(from: String, to: String): Unit? {
        val fromFamily = familyOf(from)
        val toFamily = familyOf(to)
        if (fromFamily == null || toFamily == null) return Unit
        if (fromFamily == toFamily) return Unit
        val fromRank = ENGINE_FAMILY_ORDER.indexOf(fromFamily)
        val toRank = ENGINE_FAMILY_ORDER.indexOf(toFamily)
        // An unknown family is treated as allowed: this rule is about the three that have an order, and
        // a new engine should fail loudly in review rather than silently here.
        if (fromRank < 0 || toRank < 0) return Unit
        return if (toRank < fromRank) Unit else null
    }

    /** `engine:pdf:mupdf` -> `pdf`; `core:model` -> null. */
    private fun familyOf(path: String): String? {
        val segments = path.trimStart(':').split(':')
        return if (segments.firstOrNull() == "engine") segments.getOrNull(1) else null
    }
}

/** One edge of the graph, captured at configuration time so the check can run from a cache entry. */
data class ModuleEdge(val from: String, val to: String)

/**
 * Registers the two root gates: `checkModuleGraph` (1.1-07) and `verifyAll` (1.1-12).
 *
 * Both are registered inside `gradle.projectsEvaluated` because they read state across every project —
 * the edges between modules, and which gate tasks exist — and neither is answerable until every build
 * file has been evaluated. Reading it there rather than inside `doLast` is also what keeps the task
 * compatible with the configuration cache: the edges become a declared input, not a lookup at
 * execution time.
 *
 * The hook is on `Gradle` rather than on the project because that is where Gradle 9 defines it; the
 * root project is used as the registration target.
 */
fun org.gradle.api.invocation.Gradle.registerGateTasks() {
    projectsEvaluated {
        rootProject.registerModuleGraphCheck()
        rootProject.registerVerifyAll()
        rootProject.registerCiTests()
    }
}

/**
 * `./gradlew designFidelity` — the design-fidelity report (M1 task 1.2-08).
 *
 * Renders every approved artboard from `docs/design/prototype` and builds
 * `build/design-fidelity/index.html`, which puts each Roborazzi baseline next to the artboard for the same
 * screen. **It is reviewed by eye and not pixel-diffed**, which is the plan's own instruction and the right
 * one: font rasterisation differs between Chrome and Android, so a diff would be dominated by type and would
 * say nothing about layout, colour or glass.
 *
 * ## Why an `Exec` over a Node script rather than a task that does the work
 *
 * The job needs a **Node** runtime (the prototype's own `generator/check.js` expands its `.dc.html` templates)
 * and a **browser** (to rasterise them). Neither is a JVM library and neither belongs in
 * `gradle/libs.versions.toml`: a Node toolchain pulled in through a plugin would add a dependency tree the
 * supply-chain gates (1.1-09, `checkFossClasspath`, the dependency-verification metadata) exist to keep out.
 * So Gradle's part is to *find* the two tools and to report what is missing.
 *
 * ## Why it is skipped rather than failed when the tools are absent
 *
 * A developer on a machine with no Chrome cannot fix that by editing the repository, and a hard failure would
 * make `check` unpassable for them — which is how a gate gets commented out. So the task is `onlyIf` the tools
 * resolve, and **the skip is loud**: it logs what was not found. `verifyAll` therefore stays green where the
 * report cannot be built, and the report is still built wherever it can.
 *
 * **It is deliberately not part of `check` or `verifyAll`.** It is a review artefact; a report that had to
 * regenerate on every build would either be committed (and go stale) or slow every build down.
 */
fun org.gradle.api.Project.registerDesignFidelityTask() {
    val reportDir = layout.buildDirectory.dir("design-fidelity")
    val rendererScript = file("tools/design/render-artboards/render-artboards.mjs")

    // Resolved at configuration time so `onlyIf` can report *which* tool is absent rather than a generic
    // failure. `node.exe` as well as `node`, because a Windows PATH lookup does not add the extension for a
    // plain file test and the failure would be a silent "not found" on a machine that has Node installed.
    val nodeExecutable = sequenceOf(
        providers.environmentVariable("NODE").orNull,
        "node",
        "node.exe",
    ).filterNotNull().firstOrNull { candidate ->
        if (candidate.contains('/') || candidate.contains('\\')) file(candidate).exists() else isOnPath(candidate)
    }

    val chromeExecutable = sequenceOf(
        providers.environmentVariable("CHROME_PATH").orNull,
        "C:/Program Files/Google/Chrome/Application/chrome.exe",
        "C:/Program Files (x86)/Google/Chrome/Application/chrome.exe",
        "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
        "C:/Program Files/Microsoft/Edge/Application/msedge.exe",
        "/usr/bin/google-chrome",
        "/usr/bin/chromium",
    ).filterNotNull().firstOrNull { file(it).exists() }

    // `tasks.create` rather than `tasks.register`, and the difference is not stylistic: the Kotlin DSL's
    // generated `TaskContainer` accessor (`register(name, Action<in Task>)`) **shadows** Kotlin's typed
    // `register<T>` overload inside a precompiled script plugin. `register<Exec>("designFidelity")` therefore
    // fails with "No type arguments expected", and `register("designFidelity", Exec::class.java)` hands back a
    // `Task` with no `commandLine`. `create(name, type, action)` has no generated accessor and keeps the `Exec`
    // receiver; the cost is eager creation, which for one task at configuration time is nothing.
    tasks.create("designFidelity", Exec::class.java) {
        group = "verification"
        description =
            "Builds build/design-fidelity/index.html: each artboard beside its Roborazzi baseline (M1 1.2-08)."

        // **Every input is declared, so a re-recorded baseline re-runs the report and nothing else does.** The
        // screenshot tree is the half that matters: a baseline changing in a feature module is exactly what
        // makes the report worth looking at again.
        inputs.dir(file("docs/design/prototype")).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.file(rendererScript)
        inputs.files(
            fileTree(projectDir) {
                include("**/src/test/screenshots/**/*.png")
                exclude("**/build/**")
            },
        ).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(reportDir)

        onlyIf {
            val missing = buildList {
                if (nodeExecutable == null) add("Node")
                if (chromeExecutable == null) add("Chrome or Edge")
            }
            if (missing.isNotEmpty()) {
                logger.lifecycle(
                    "[designFidelity] SKIPPED: no ${missing.joinToString(" and ")} found. The report needs " +
                        "Node (the prototype's generator/check.js expands the .dc.html templates) and a " +
                        "browser (to rasterise them). Set NODE and CHROME_PATH, or install either. " +
                        "Everything else in `verifyAll` still runs.",
                )
            }
            missing.isEmpty()
        }

        doFirst { reportDir.get().asFile.mkdirs() }

        val arguments = mutableListOf(
            rendererScript.absolutePath,
            "--out",
            reportDir.get().asFile.absolutePath,
            "--screenshots",
            projectDir.absolutePath,
            "--prototype",
            file("docs/design/prototype").absolutePath,
        )
        if (chromeExecutable != null) {
            arguments += listOf("--chrome", chromeExecutable)
        }
        commandLine(listOf(nodeExecutable ?: "node") + arguments)
    }
}

/**
 * `true` when [name] resolves on `PATH`.
 *
 * Gradle has no portable "which", and the alternative — letting the task run and fail inside Node — loses the
 * specific message naming the missing tool.
 */
private fun org.gradle.api.Project.isOnPath(name: String): Boolean {
    val path = System.getenv("PATH") ?: return false
    return path.split(java.io.File.pathSeparator).any { dir ->
        dir.isNotBlank() && file("$dir${java.io.File.separator}$name").exists()
    }
}

private fun org.gradle.api.Project.registerModuleGraphCheck() {
    val edges = allprojects
        .sortedBy { it.path }
        .flatMap { candidate: org.gradle.api.Project ->
            candidate.configurations.flatMap { configuration: org.gradle.api.artifacts.Configuration ->
                // `allDependencies` is every declared dependency, including one a convention plugin
                // added; `dependencies` would miss those, and a convention-added edge is exactly the
                // kind this gate exists to catch.
                //
                // The target is read from the dependency's name, which is its project path
                // (`:core:model`). Gradle 9 dropped the `dependencyProject` accessor, and the name is
                // the path: `ProjectDependency` is constructed from a project and its name *is* that
                // project's `path`.
                configuration.allDependencies
                    .filterIsInstance<ProjectDependency>()
                    // `dependency.path` is the *target* project's path (`:core:model`) — the `group` is
                    // the target's group too. A self-edge is skipped: a module declaring a dependency on
                    // itself is a different mistake and not this gate's business.
                    .map { dependency: ProjectDependency -> dependency.path }
                    .filter { target: String -> target != candidate.path && target.startsWith(":") }
                    .map { target: String -> ModuleEdge(from = candidate.path, to = target) }
            }
        }
        .distinct()
        .sortedWith(compareBy({ it.from }, { it.to }))

    val findings = edges.mapNotNull { edge -> ModuleGraph.findingFor(edge.from, edge.to) }

    // Captured now, not read in `doLast`: a closure that touches the project model at execution time
    // is what makes a task incompatible with the configuration cache (the project reference is null on
    // a cache hit).
    val moduleCount = allprojects.size

    tasks.register("checkModuleGraph") {
        group = "verification"
        description = "Fails if a module depends on a module its architecture kind forbids (ADR-0014)."
        // The graph is an input, so a change to it re-runs the check and an unchanged one is up to date.
        inputs.property("moduleEdges", edges.map { "${it.from}->${it.to}" })
        inputs.property("moduleGraphFindings", findings)

        doLast {
            if (findings.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    buildString {
                        appendLine("The module graph breaks ADR-0014:")
                        findings.forEach { appendLine("  - $it") }
                        append("See ADR-0014 for what each module kind may depend on.")
                    },
                )
            }
            logger.lifecycle(
                "[checkModuleGraph] $moduleCount projects, ${edges.size} dependency edges, no violation",
            )
        }
    }
}

private fun org.gradle.api.Project.registerVerifyAll() {
    // The variants the definition of done names: the three flavours, debug and R8 release (D12 adds fossOffline).
    val offline = AndroidConfig.OFFLINE_FLAVOR.replaceFirstChar { it.uppercaseChar() }
    val assemble = listOf(
        "assembleFossDebug",
        "assemblePlayDebug",
        "assembleFossRelease",
        "assemblePlayRelease",
        "assemble${offline}Debug",
        "assemble${offline}Release",
    )

    // Gates that exist today, plus the three a later task in this phase registers and the interop
    // tasks a later phase adds. Resolved by name and skipped when absent, so listing one early does
    // not break the build in the meantime.
    val gates = listOf(
        "check",
        "checkModuleGraph",
        "verifyRoborazzi",
        "ktlintCheck",
        "spdxCheck",
        "checkFossClasspath",
        // The offline manifest gate (D12): the merged fossOffline manifests carry no network permission.
        "checkOfflineManifest",
    )

    val targets = (assemble + gates)
        .distinct()
        .flatMap { name -> allprojects.mapNotNull { candidate -> candidate.tasks.findByName(name) } }
        .distinctBy { "${it.project.path}:${it.name}" }

    // **The names are computed here, at configuration time, and only strings reach the action.**
    //
    // The first version captured the `Task` objects and read `it.project.path` inside `doLast`. Under the
    // configuration cache the tasks are deserialised into the action as nulls, and the failure is
    // `Cannot invoke "org.gradle.api.Task.getProject()" because "it" is null` — which names neither
    // `verifyAll` nor the cache, and only appears on a second run, when the cached entry is replayed.
    //
    // It went unnoticed for a whole phase because `verifyAll` had only ever been dry-run: `--dry-run`
    // resolves the graph without executing the action. It surfaced the first time the gate actually ran.
    val gateNames = targets.map { "${it.project.path}:${it.name}" }.sorted()

    tasks.register("verifyAll") {
        group = "verification"
        description = "Every host-side gate the plan requires before a merge (M1 plan 1.1-12)."
        dependsOn(targets)
        doLast {
            logger.lifecycle("[verifyAll] ${gateNames.size} tasks passed:")
            gateNames.forEach { logger.lifecycle("  - $it") }
        }
    }
}

/**
 * `./gradlew ciTests -Popenscanner.ciShard=2/5` — one share of every module's unit tests and screenshot comparison, for CI.
 *
 * A CI runner has a fraction of a workstation's memory and cores, and the whole suite in one job runs for hours, so CI runs it as
 * several jobs side by side. Each module goes to one shard: the modules, sorted by path, are dealt out in turn, so the heavy feature
 * modules are spread across the shards rather than landing in one. Every module is in exactly one shard, so the shards together run
 * what `verifyAll` runs for tests.
 *
 * Each module's task is the one that both runs its tests and compares its screenshots: `verifyRoborazziDebug` on an Android
 * module (the app's `verifyRoborazziFossDebug`, the variant the screenshot baselines are recorded from), and `test` on a JVM module.
 * Without the property, `ciTests` is every module, in one go.
 */
private fun org.gradle.api.Project.registerCiTests() {
    val shard = providers.gradleProperty("openscanner.ciShard").orNull
    val (index, count) = if (shard == null) {
        1 to 1
    } else {
        val parts = shard.split('/').mapNotNull { it.trim().toIntOrNull() }
        require(parts.size == 2 && parts[1] >= 1 && parts[0] in 1..parts[1]) {
            "openscanner.ciShard is <index>/<count>, with 1 <= index <= count: got '$shard'"
        }
        parts[0] to parts[1]
    }
    val perModule = subprojects.sortedBy { it.path }.mapNotNull { module ->
        sequenceOf("verifyRoborazziFossDebug", "verifyRoborazziDebug", "test")
            .firstNotNullOfOrNull { name -> module.tasks.findByName(name) }
    }
    val mine = perModule.filterIndexed { position, _ -> position % count == index - 1 }
    val names = mine.map { "${it.project.path}:${it.name}" }
    tasks.register("ciTests") {
        group = "verification"
        description = "Shard $index of $count of every module's unit tests and screenshot comparison (openscanner.ciShard)."
        dependsOn(mine)
        doLast {
            logger.lifecycle("[ciTests] shard $index/$count, ${names.size} modules:")
            names.forEach { logger.lifecycle("  - $it") }
        }
    }
}
