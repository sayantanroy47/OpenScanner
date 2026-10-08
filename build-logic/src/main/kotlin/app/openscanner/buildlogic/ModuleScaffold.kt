// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File

/**
 * `./gradlew newModule -Pkind=feature|capture|engine -Pname=…` (M1 plan 1.1-20).
 *
 * ## Why a Gradle task and not a script
 *
 * The plan's requirement is *"it works on Windows and Linux, so no shell scripts are needed"*, and that is
 * a correctness requirement rather than tidiness: this repository is developed on Windows and built on
 * Linux, and a `.sh` generator is a generator that works for exactly one of them. Gradle is already the one
 * tool both have.
 *
 * `settings.gradle.kts` discovers any folder under `core/`, `engine/`, `feature/`, `capture/` or
 * `destinations/` that contains a `build.gradle.kts`, so this task **writes files and nothing else**. There
 * is no registry to update and no list to keep in step, which is the property ADR-0014 wanted.
 *
 * ## What it refuses to do
 *
 * It refuses to overwrite. A generator that silently replaces an existing module's `build.gradle.kts`
 * destroys work that has no other copy, and the mistake is one keystroke away — `-Pname=library` when the
 * module is `libraries` is a typo, not an intention.
 */
fun Project.registerNewModuleTask() {
    val root = projectDir
    tasks.register("newModule") {
        group = "openscanner"
        description = "Creates a module skeleton: ./gradlew newModule -Pkind=feature|capture|engine -Pname=<name>"

        // Read at configuration time into locals, so the action does not close over the project — a
        // `doLast` that touches `project` fails the configuration cache with a message that names neither
        // the task nor the cache.
        val kind = providers.gradleProperty("kind").orNull
        val name = providers.gradleProperty("name").orNull

        doLast {
            val plan = planModule(kind = kind, name = name, root = root)
            plan.files.forEach { (file, content) ->
                check(!file.exists()) {
                    "${file.relativeTo(root).invariantSeparatorsPath} already exists. This task never " +
                        "overwrites: delete the module first if you mean to replace it."
                }
            }
            plan.files.forEach { (file, content) ->
                file.parentFile.mkdirs()
                file.writeText(content)
            }

            logger.lifecycle(
                buildString {
                    appendLine("[newModule] created ${plan.path}")
                    plan.files.keys
                        .map { it.relativeTo(root).invariantSeparatorsPath }
                        .sorted()
                        .forEach { appendLine("  + $it") }
                    append("Next: nothing to register — settings.gradle.kts discovers it. Run ")
                    append("`./gradlew ${plan.verifyHint()}` to check it.")
                },
            )
        }
    }
}

/** The files a new module needs, and where they go. */
internal data class ModulePlan(
    /** The Gradle path, e.g. `:feature:scan`. */
    val path: String,
    /** Absolute file to its content. */
    val files: Map<File, String>,
) {
    /**
     * A command that checks what was just created.
     *
     * A split module has no task at [path] itself — `:feature:scan:ktlintCheck` does not exist, because
     * `:feature:scan` is a folder and the projects are its `api` and `impl` children. The first version of
     * this message printed exactly that non-existent path, which is a small thing that costs a developer a
     * confused minute at the moment they are least familiar with the repository.
     */
    fun verifyHint(): String =
        if (files.keys.any { it.parentFile.name == "api" }) {
            "$path:api:ktlintCheck $path:impl:ktlintCheck"
        } else {
            "$path:ktlintCheck"
        }
}

/**
 * Works out every file a module of [kind] named [name] needs.
 *
 * Separated from the task so it can be tested without running Gradle — and it is tested, in
 * `ModuleScaffoldTest`, because a generator whose output nobody checks is a generator that produces modules
 * that do not build.
 *
 * @throws GradleException when the arguments are missing or a kind this repository does not have.
 */
internal fun planModule(kind: String?, name: String?, root: File): ModulePlan {
    if (kind.isNullOrBlank() || name.isNullOrBlank()) {
        throw GradleException(
            "newModule needs both -Pkind and -Pname. " +
                "For example: ./gradlew newModule -Pkind=feature -Pname=scan",
        )
    }
    val validKinds = listOf("feature", "capture", "engine")
    if (kind !in validKinds) {
        throw GradleException("Unknown -Pkind=$kind. This repository has: ${validKinds.joinToString(", ")}.")
    }
    // A Gradle path segment, a directory name and a **package** segment at once. The package rule is the
    // binding one: ktlint's `package-name` forbids underscores and Kotlin forbids hyphens, so the only
    // legal shape is a single lower-case word. That is not a simplification this task chose — it is what
    // every module in the repository already does (`idcard`, `sendto`, `whiteboard`), and an earlier
    // version of this generator accepted `-Pname=probe-thing` and produced a module that failed
    // `ktlintCheck` on the day it was created.
    if (!name.matches(Regex("[a-z][a-z0-9]*"))) {
        throw GradleException(
            "Invalid -Pname=$name. Use a single lower-case word of letters and digits, starting with a " +
                "letter — `idcard`, `sendto`, `receipt`. Hyphens and underscores are rejected because the " +
                "name is also a Java package segment, where neither is legal.",
        )
    }

    val segment = name

    // `feature` and `capture` are split into an `api` contract and an `impl` that the shell wires; an
    // engine is one module, because its interface is its API.
    val modules = if (kind == "engine") listOf("") else listOf("api", "impl")

    val files = LinkedHashMap<File, String>()
    modules.forEach { suffix ->
        val modulePath = listOf(kind, name, suffix).filter { it.isNotEmpty() }.joinToString(":")
        val dir = File(root, modulePath.replace(':', '/'))
        val packagePath = "$kind/$segment" + if (suffix.isEmpty()) "" else "/$suffix"
        val namespace = "app.openscanner." + modulePath.replace(':', '.')
        val sourceDir = File(dir, "src/main/kotlin/app/openscanner/$packagePath")
        val stringPrefix = "os_" + modulePath.replace(':', '_') + "_"
        // The class name carries the module *and* the source set, because `ProbeThing` would collide with
        // a real declaration the moment somebody adds one, and the placeholder is meant to be deleted
        // rather than kept.
        val className = kind.toClassName() + segment.toClassName() + suffix.toClassName()

        files[File(dir, "build.gradle.kts")] = buildFile(kind)
        files[File(dir, "src/main/AndroidManifest.xml")] = ANDROID_MANIFEST
        files[File(dir, "src/main/res/values/strings.xml")] = stringsFile(stringPrefix, name)
        // File name matches the declaration, because ktlint's `filename` rule requires it. The first
        // version wrote `ProbeThingImplMarker.kt` holding `object ProbeThingImplMarker`, which is a
        // violation the moment the file is created.
        files[File(sourceDir, "$className.kt")] = markerFile(namespace, className)
        // The host lane, with one test that passes. A module whose first test fails is a module somebody
        // deletes; a module with no test at all is one that stays untested.
        files[File(dir, "src/test/kotlin/app/openscanner/$packagePath/${className}Test.kt")] =
            testFile(namespace, className)
    }

    return ModulePlan(path = ":" + listOf(kind, name).joinToString(":"), files = files)
}

/** `idcard` -> `IdCard`. The name is a single word, so this only upper-cases its first letter. */
private fun String.toClassName(): String = replaceFirstChar { it.uppercaseChar() }

private fun buildFile(kind: String): String = """
// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
${if (kind == "engine") "    // An engine's API module is `openscanner.kotlin.jvm`; the Android one is where the native\n    // library and its JNI bridge live (ADR-0013).\n" else ""}}
""".trimStart()

private fun stringsFile(prefix: String, name: String): String = """
<?xml version="1.0" encoding="utf-8"?>
<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<resources>
    <!--
      Every string this module owns is prefixed with the module's own path, which is what keeps two
      modules from colliding over a name like `title`. `resourcePrefixFor` in the build logic enforces
      the prefix, so an unprefixed name fails the build rather than shipping.
    -->
    <string name="${prefix}title">${name.replaceFirstChar { it.uppercaseChar() }}</string>
</resources>
""".trimStart()

private fun markerFile(namespace: String, className: String): String = """
// SPDX-License-Identifier: AGPL-3.0-or-later
package $namespace

/**
 * A placeholder so the module compiles.
 *
 * Delete it with the module's first real declaration. It exists because an empty Kotlin source set is a
 * source set ktlint and `spdxCheck` have nothing to look at, and a module that fails its own gates on the
 * day it is created is a module that gets its gates disabled.
 */
internal object $className
""".trimStart()

private fun testFile(namespace: String, className: String): String = """
// SPDX-License-Identifier: AGPL-3.0-or-later
package $namespace

import org.junit.Test
import kotlin.test.assertNotNull

/**
 * A first test, so the host lane is wired before the first real assertion arrives.
 *
 * A module whose test source set does not compile is discovered at the worst moment — when somebody adds
 * the first test for a real reason and has to fix the build setup first.
 */
class ${className}Test {
    @Test
    fun `the module's host lane runs`() {
        assertNotNull($className)
    }
}
""".trimStart()

/**
 * The module manifest.
 *
 * No `package` attribute: AGP 9 takes the namespace from the build file, and a manifest that declares one
 * fails the build with a message about a deprecated attribute.
 */
private const val ANDROID_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<manifest xmlns:android="http://schemas.android.com/apk/res/android" />
"""

/** The task's own name, in one place, because the KDoc and the error messages both quote it. */
internal const val NEW_MODULE_TASK: String = "newModule"
