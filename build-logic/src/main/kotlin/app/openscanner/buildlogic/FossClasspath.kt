// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.DependencyResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

/**
 * The `foss` classpath gate (M1 plan 1.1-09).
 *
 * ADR-0006 splits the app into `foss` (what F-Droid can distribute) and `play`. The two flavours ship the
 * same engines in v1.0, so the difference is exactly one thing: **`foss` carries no proprietary Google
 * dependency**. That is a promise about the whole transitive closure, not about the lines in a build file,
 * and a build file cannot keep it on its own — a library that adds Play Services in a patch release would
 * break it with no edit here.
 *
 * So this resolves the real runtime classpaths and refuses to build if a forbidden group appears anywhere
 * in one. The three groups are the ones that would ship `com.google.android.gms` (Play Services, including
 * ML Kit's bundled models), `com.google.mlkit` itself, and Firebase.
 *
 * Both a **release** and a **debug** classpath are checked. A release classpath is what ships, and a debug
 * one is where a forbidden dependency usually appears first: a developer adds a Play Services test helper,
 * and the release build is the last place anyone looks.
 *
 * ## Why there is one task and not one per configuration
 *
 * The first version registered a task per configuration and an aggregate that found them by name. The
 * names it derived did not match the ones it registered, so `findByName` returned null, the aggregate
 * ended up depending on **nothing**, and it reported success while checking nothing at all. A gate that
 * silently passes is worse than no gate, and the only defence is to give the task its inputs directly
 * rather than by name.
 *
 * ## Why the coordinates are a `ListProperty`
 *
 * Resolving the graph produces `ResolvedComponentResult`, which is not serializable and would break the
 * configuration cache. Mapping it to `List<String>` inside a provider keeps the resolution lazy — Gradle
 * evaluates the provider when it fingerprints the task, not while configuring — and leaves only strings
 * for the cache to store.
 */
fun Project.registerFossClasspathCheck() {
    // Deferred to `afterEvaluate` because AGP creates the flavoured configurations (`fossRelease…`,
    // `fossDebug…`) during *its* afterEvaluate, which runs after the module's own build script. Reading
    // them eagerly here finds neither, and the failure is a silent skip rather than an error: the gate
    // reported "has none of [fossReleaseRuntimeClasspath, …], so no gate is registered here" and the build
    // then failed for an unrelated reason, which is exactly the kind of quiet nothing this check exists to
    // prevent.
    afterEvaluate {
        registerFossClasspathTasks()
    }
}

private fun Project.registerFossClasspathTasks() {
    val forbidden = listOf("com.google.android.gms", "com.google.mlkit", "com.google.firebase")
    // `fossOffline` is a `foss` build without INTERNET (D12), so its classpath carries the same promise and is checked the same way.
    val configurationNames = listOf(
        "fossReleaseRuntimeClasspath",
        "fossDebugRuntimeClasspath",
        "${AndroidConfig.OFFLINE_FLAVOR}ReleaseRuntimeClasspath",
        "${AndroidConfig.OFFLINE_FLAVOR}DebugRuntimeClasspath",
    )

    val configurations: List<Pair<String, Configuration>> = configurationNames.mapNotNull { name: String ->
        configurations.findByName(name)?.let { configuration: Configuration -> name to configuration }
    }

    // A task with no classpath to inspect would be a gate that cannot fail, so say so loudly. `app` always
    // has both; a module that does not is not the place for this check, and the difference matters.
    if (configurations.isEmpty()) {
        logger.lifecycle(
            "[checkFossClasspath] ${path} has none of $configurationNames, so no gate is registered here",
        )
        return
    }

    val coordinates = objects.listProperty(String::class.java).apply {
        // One flat list, prefixed with the configuration it came from, so a failure names which classpath
        // carried the offender.
        configurations.forEach { (name, configuration) ->
            addAll(
                configuration.incoming.resolutionResult.rootComponent.map { root ->
                    root.flatten().mapNotNull { component -> component.moduleCoordinate()?.let { "$name|$it" } }
                },
            )
        }
    }

    tasks.register("checkFossClasspath") {
        group = "verification"
        description = "Fails if a resolvable `foss` runtime classpath contains a proprietary dependency."

        inputs.property("fossClasspaths", coordinates)
        inputs.property("forbiddenGroups", forbidden)

        // Captured as locals: a `doLast` that closes over this project would break the configuration
        // cache, and the failure names neither the task nor the cache.
        val forbiddenGroups = forbidden
        val checked = configurations.map { (name, _) -> name }

        doLast {
            val resolved = coordinates.get()
            val offenders = resolved.filter { entry ->
                val coordinate = entry.substringAfter('|')
                forbiddenGroups.any { group -> coordinate.startsWith("$group:") }
            }

            if (offenders.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    buildString {
                        appendLine("A `foss` runtime classpath contains proprietary Google dependencies:")
                        offenders.forEach { appendLine("  - ${it.replace('|', ' ')}") }
                        append(
                            "The `foss` flavour must be distributable by F-Droid, so it carries no Play " +
                                "Services, ML Kit or Firebase (ADR-0006). Move the dependency to the `play` " +
                                "flavour, or find an open replacement.",
                        )
                    },
                )
            }
            logger.lifecycle(
                "[checkFossClasspath] ${checked.joinToString()} : ${resolved.size} components, none proprietary",
            )
        }
    }
}

/** Every component in the graph, root first, without following a cycle twice. */
private fun ResolvedComponentResult.flatten(): List<ResolvedComponentResult> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<ResolvedComponentResult>()
    fun visit(component: ResolvedComponentResult) {
        if (!seen.add(component.id.displayName)) return
        out += component
        component.dependencies.forEach { dependency: DependencyResult ->
            // A dependency on a component that could not be resolved has no `selected`; Gradle reports
            // that itself rather than this gate.
            val selected = (dependency as? ResolvedDependencyResult)?.selected
            if (selected != null) visit(selected)
        }
    }
    visit(this)
    return out
}

/**
 * `group:module:version` for a module component, or null for anything else.
 *
 * A project dependency and a file dependency have no coordinate, and neither is what this gate is about:
 * a module in this repository is ours, and a file is a local artifact a human put there.
 */
private fun ResolvedComponentResult.moduleCoordinate(): String? {
    val id = id as? ModuleComponentIdentifier ?: return null
    return "${id.group}:${id.module}:${id.version}"
}
