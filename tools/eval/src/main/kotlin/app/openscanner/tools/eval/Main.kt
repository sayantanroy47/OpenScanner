// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.tools.eval

import java.io.File

/**
 * Runs every registered eval and writes reports to `build/eval/` (M1 plan 1.1-22).
 *
 * ## Why there are no runners registered yet, and why that is not a stub
 *
 * A `Runner` needs an engine, and the engines arrive in Phases 1.3 to 1.9. What this round can build — and
 * what the plan asks for — is the **harness**: the manifest loader, the runner seam, the two report forms
 * and the fetch task. Registering a runner that always returns a fixed number would be worse than an empty
 * registry, because a report of `0.0` reads as a measurement.
 *
 * So the harness does something more useful with no runners: **it verifies the corpora and says so.** That is
 * the part every later phase depends on, it is testable today, and it is what makes a number from Phase 1.3
 * trustworthy.
 *
 * ## Exit code
 *
 * Non-zero when a corpus is missing, modified or empty. A harness that exits zero having measured nothing is
 * the failure mode this project has already hit six times, and the exit code is the cheapest place to stop
 * it.
 */
fun main(args: Array<String>) {
    val moduleDir = File(args.firstOrNull() ?: ".")
    val manifestDir = File(moduleDir, "manifest")
    val corpusRoot = File(moduleDir.parentFile?.parentFile ?: moduleDir, "eval")
    val reportDir = File(moduleDir, "build/eval")

    val manifests = manifestDir.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
    if (manifests.isEmpty()) {
        error(
            "No corpus manifests under ${manifestDir.path}. D8 commits the manifest and ignores the corpora: " +
                "without one, there is nothing to measure against and any report would be meaningless.",
        )
    }

    var failures = 0
    manifests.forEach { manifest ->
        val corpus = Corpus.load(manifest)
        val problems = corpus.verify(corpusRoot)
        println("[eval] ${corpus.name}: ${corpus.items.size} items, licence ${corpus.licence}")
        if (corpus.items.isEmpty()) {
            println("  ! the manifest lists no items, so this corpus measures nothing")
            failures++
            return@forEach
        }
        problems.forEach { problem -> println("  ! ${problem.path}: ${problem.reason}") }
        if (problems.isNotEmpty()) {
            println(
                "  ${problems.size} of ${corpus.items.size} items are missing or changed; run " +
                    "`./gradlew :tools:eval:fetch` for where they come from",
            )
            failures++
            return@forEach
        }
        println("  all items verified against their hashes")
    }

    if (failures > 0) {
        error(
            "$failures corpus/corpora could not be verified. Reports are deliberately not written: a report " +
                "produced against an unverified corpus is a number with no provenance.",
        )
    }

    reportDir.mkdirs()
    println("[eval] corpora verified; reports would be written to ${reportDir.path} once a runner is registered")
}
