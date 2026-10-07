import app.openscanner.buildlogic.catalog
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.ConfigurableFileTree
import org.gradle.api.tasks.JavaExec
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register

/**
 * ktlint, as a Gradle task on every module (M1 plan 1.1-05).
 *
 * ktlint runs as a `JavaExec` over the CLI rather than through a Gradle plugin because the CLI is the
 * one form whose rules are pinned by the version catalog: a plugin would bring its own ktlint version,
 * and there would then be two numbers to keep in step.
 *
 * Two tasks, and the distinction matters:
 *
 * - `ktlintCheck` fails the build on a violation and is part of `verifyAll`. It is what the CI gate
 *   will call once the owner schedules CI.
 * - `ktlintFormat` rewrites the files instead. It is deliberately not part of any aggregate task: a
 *   formatter that runs itself is a formatter nobody reads the diff of.
 *
 * The repository root's `.editorconfig` is the authority on style. ktlint reads it itself, which is
 * why nothing here states a rule.
 *
 * **Formatting is `-F`, never `--format`.** ktlint 1.8's own help lists `-F` as the auto-correct flag,
 * and it accepts `--format` without complaint while rewriting nothing at all — so a task wired with the
 * long form exits 1 and prints real violations, which reads as a violation that cannot be fixed rather
 * than as a flag that does not work. That cost an hour once; it is why the flag is spelled out in the
 * task below as well as here.
 */
applyKtlint()

private fun Project.applyKtlint() {
    val ktlint = configurations.create("ktlintCli") {
        isCanBeConsumed = false
        isCanBeResolved = true
        description = "The ktlint CLI and rulesets that check and format this repository."
    }

    dependencies {
        add(ktlint.name, catalog.findLibrary("ktlint-cli").get())
        add(ktlint.name, catalog.findLibrary("ktlint-ruleset-standard").get())
    }

    /**
     * The sources ktlint looks at.
     *
     * `src/` covers every source set — `main`, `test`, `androidTest` — without naming them, so a module
     * that adds one is checked with no edit here. `build/` is excluded because it holds generated
     * Kotlin, and a generated file is not the author's to format.
     */
    val sources = fileTree(projectDir) {
        include("src/**/*.kt", "src/**/*.kts")
        exclude("**/build/**")
    }

    registerKtlintTask(ktlint, sources, formatting = false)
    registerKtlintTask(ktlint, sources, formatting = true)
}

private fun Project.registerKtlintTask(
    ktlint: Configuration,
    sources: ConfigurableFileTree,
    formatting: Boolean,
) {
    tasks.register<JavaExec>(if (formatting) "ktlintFormat" else "ktlintCheck") {
        group = "verification"
        description = if (formatting) {
            "Rewrites this module's Kotlin to match .editorconfig."
        } else {
            "Fails on any ktlint violation in this module."
        }
        // A module with no Kotlin at all — a resource-only module — has nothing to check, and a task
        // that would always pass is noise in the task list.
        enabled = sources.files.isNotEmpty()

        mainClass.set("com.pinterest.ktlint.Main")
        classpath = ktlint
        // `--relative` keeps the output readable from the repository root; `--log-level=error` keeps it
        // to violations rather than to ktlint's own progress.
        //
        // Formatting is `-F`, not `--format`: ktlint 1.8's own help lists `-F` as the auto-correct flag,
        // and it accepts `--format` without complaint while rewriting nothing at all. A long form that
        // silently does not format is worse than an unknown flag, because the task still exits 1 and
        // reads like a violation that cannot be fixed. It is spelled out here so it costs an hour once.
        args(
            buildList {
                add("--relative")
                add("--log-level=error")
                if (formatting) {
                    add("-F")
                    add("--experimental")
                }
                addAll(sources.files.map { it.relativeTo(projectDir).invariantSeparatorsPath })
            },
        )

        // The rule set is an input, so a ktlint upgrade re-runs the check rather than restoring a
        // cached pass.
        inputs.files(sources)
        inputs.files(ktlint)
        outputs.upToDateWhen { !formatting }
    }
}
