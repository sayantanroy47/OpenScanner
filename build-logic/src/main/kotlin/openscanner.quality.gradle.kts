// SPDX-License-Identifier: AGPL-3.0-or-later
import app.openscanner.buildlogic.catalog
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.ConfigurableFileTree
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register

plugins {
    // Roborazzi, for the screenshot lane (1.1-11). Applied here rather than in `app` because
    // `verifyRoborazzi` must exist on **every** module that has screenshots: `verifyAll` resolves gates by
    // name across all projects, so a module without the plugin contributes no `verifyRoborazzi` task and
    // its screenshots are silently never compared. That is the same silent-skip failure the
    // `checkFossClasspath` gate hit twice.
    id("io.github.takahirom.roborazzi")
}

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
declareScreenshotBaselinesAsTestInputs()

/**
 * Makes a module's screenshot baselines an input of its unit-test task (M1 plan 1.1-11).
 *
 * **Without this, `verifyRoborazzi` can report success without comparing anything.** Roborazzi drives
 * verification *through* the `Test` task — `verifyRoborazziDebug` depends on `testDebugUnitTest`, and the
 * comparison happens inside it — so a `Test` task that Gradle considers up to date is skipped entirely and
 * the verification goes with it. The baselines under `src/test/screenshots` are not among that task's
 * declared inputs, so editing one does not invalidate it.
 *
 * That was found the direct way: a baseline was overwritten with a *different variant's* image and
 * `verifyRoborazziDebug` reported BUILD SUCCESSFUL in 16 s. Forcing the run with `--rerun-tasks` then
 * failed correctly, naming the file and the variant. A gate that has to be forced to work is not a gate,
 * and this is the same class of silent skip as the ones `verifyRoborazzi` itself and `spdxCheck` were
 * caught by.
 *
 * Declaring the inputs is better than `outputs.upToDateWhen { false }` here, and the difference is
 * measurable: force-rerunning would re-run the whole unit-test suite on every invocation, while this
 * re-runs it only when the code or a baseline actually changed. `ktlintCheck` uses the blunter form
 * because it *is* the check; this task is a test suite that also verifies images.
 *
 * The tree is optional, so a module with no baselines — every module without a screenshot test — declares
 * nothing and keeps its normal caching.
 */
private fun Project.declareScreenshotBaselinesAsTestInputs() {
    val baselines = fileTree(projectDir) {
        include("src/test/screenshots/**/*.png")
    }

    tasks.withType<Test>().configureEach {
        inputs.files(baselines).withPropertyName("screenshotBaselines").optional()
    }
}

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
    registerSpdxTask()
}

/**
 * The SPDX identifier (M1 plan 1.1-10).
 *
 * Every source file states its licence in its first lines, in the form the SPDX specification defines, so
 * a file copied out of this repository carries its terms with it. The project is AGPL-3.0-or-later, and
 * that matters more here than in most projects: MuPDF is AGPL too, so the licence is not decoration — it
 * is the reason a public binary has to come with source (`docs/ROADMAP.md` section 4).
 *
 * Three comment shapes, because a marker differs by language:
 *
 * ```
 * // SPDX-License-Identifier: AGPL-3.0-or-later      .kt, .kts
 * <!-- SPDX-License-Identifier: ... -->             .xml, .html
 * # SPDX-License-Identifier: ...                    .pro (ProGuard)
 * ```
 *
 * Two placement rules, and both are forced by the format rather than chosen:
 *
 * - an XML file must carry its `<?xml ... ?>` declaration first, because a comment cannot precede it;
 * - a precompiled script plugin must place the identifier **below** its `import` block, because Kotlin
 *   requires imports to come before any other declaration.
 *
 * Both are covered by looking within the first few lines rather than only at line 1.
 */
private fun Project.registerSpdxTask() {
    /**
     * The files that carry a header.
     *
     * `src/` again, plus the root build scripts and the icon vectors. `.webp`/`.ttf`/`.png` are binary and
     * a header would corrupt them; `gradle-wrapper.properties` is generated by Gradle, not authored here.
     */
    val spdxSources = fileTree(projectDir) {
        // `**/*.gradle.kts` rather than `**/*.kts` because build-logic's convention plugins are named
        // `<id>.gradle.kts` and live under `src/`; a plain `*.kts` pattern would miss exactly the files
        // this module contributes.
        include("src/**/*.kt", "src/**/*.kts", "src/**/*.gradle.kts", "src/**/*.xml", "src/**/*.html")
        include("*.gradle.kts", "*.pro")
        exclude("**/build/**")
    }

    tasks.register("spdxCheck") {
        group = "verification"
        description = "Fails if a source file does not state its SPDX licence identifier (1.1-10)."
        enabled = spdxSources.files.isNotEmpty()
        inputs.files(spdxSources)

        // Read into locals before the task action. A `doLast` lambda that closes over a property of the
        // precompiled script plugin captures the *script instance*, which is null when the configuration
        // cache replays the task — and the failure names neither the task nor the cache: first
        // `Cannot read field "SPDX_SEARCH_DEPTH" because "$this" is null`, then
        // `Cannot invoke "Project.getProjectDir()" because "<local4>" is null`. Locals are serialised with
        // the action, so they survive.
        val identifier = SPDX_IDENTIFIER
        val depth = SPDX_SEARCH_DEPTH
        val moduleDir = projectDir

        doLast {
            val missing = spdxSources.files
                .sortedBy { it.path }
                .filterNot { file ->
                    // Within the first few lines, not on line 1: an XML file must carry its
                    // `<?xml ... ?>` declaration first, and a comment cannot precede that.
                    file.useLines { lines -> lines.take(depth).any { it.contains(identifier) } }
                }
                .map { it.relativeTo(moduleDir).invariantSeparatorsPath }

            if (missing.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    buildString {
                        appendLine("These files do not state their licence identifier:")
                        missing.forEach { appendLine("  - $it") }
                        append(
                            "Add `// $identifier` as the first line, or for XML directly under the " +
                                "`<?xml ... ?>` declaration as `<!-- $identifier -->`. A script plugin " +
                                "must place it below its `import` block, since imports come first there.",
                        )
                    },
                )
            }
            logger.lifecycle("[spdxCheck] ${spdxSources.files.size} files carry an SPDX identifier")
        }
    }
}

/**
 * The identifier itself, which is what a reader greps for.
 *
 * `val`, not `const val`: a precompiled script plugin's body is an implicit class, and a `const` is only
 * legal at a top level, in a named object or in a companion.
 */
private val SPDX_IDENTIFIER = "SPDX-License-Identifier: AGPL-3.0-or-later"

/** How far in the identifier may sit, to allow an XML declaration above it. */
private val SPDX_SEARCH_DEPTH = 3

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
        // Formatting is `-F`, not `--format`: ktlint's own help lists `-F` as the auto-correct flag, and it
        // accepts `--format` without complaint while rewriting nothing at all. A long form that silently
        // does not format is worse than an unknown flag, because the task still exits 1 and reads like a
        // violation that cannot be fixed. It is spelled out here so it costs an hour once.
        //
        // **`--experimental` is gone, and its removal is why this task was broken (round 32).** ktlint 1.8
        // dropped the flag when auto-correct stopped being experimental, and passing an unknown option is
        // fatal: `Error: no such option --experimental`, exit 1, no formatting. So `ktlintFormat` had been
        // dead since the catalog moved to 1.8 — and the task's own KDoc above explains the *other* way this
        // task silently does nothing, which is how a second one went unnoticed. A formatter that fails loudly
        // is recoverable; one that appears to run and rewrites nothing is not.
        args(
            buildList {
                add("--relative")
                add("--log-level=error")
                if (formatting) {
                    add("-F")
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
