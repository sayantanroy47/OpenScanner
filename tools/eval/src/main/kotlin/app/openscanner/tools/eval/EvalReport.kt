// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.tools.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One eval run's result, in the two forms this harness writes (1.1-22).
 *
 * @property corpus the corpus's name, so a report found on its own still says what it measured.
 * @property corpusLicence the corpus's licence, carried into the report deliberately: a number derived from
 *   a dataset inherits that dataset's terms, and a report that omits the licence is a number nobody can
 *   publish.
 * @property runner the runner's name.
 * @property engineVersions the versions that produced the number. An eval result without these is not
 *   reproducible, and a number that cannot be reproduced is an anecdote.
 * @property items one row per corpus item, in manifest order.
 */
@Serializable
data class EvalReport(
    val corpus: String,
    val corpusLicence: String,
    val runner: String,
    val engineVersions: Map<String, String> = emptyMap(),
    val items: List<ItemResult>,
) {
    /** The mean of every metric across the items that produced it, skipping failures. */
    val means: Map<String, Double>
        get() = items
            .filter { it.failure == null }
            .flatMap { it.metrics.entries }
            .groupBy({ it.key }, { it.value })
            .mapValues { (_, values) -> values.average() }
            .toSortedMap()

    /** How many items a runner could not process. Reported rather than hidden: a mean over 3 of 20 items is not a result. */
    val failures: Int get() = items.count { it.failure != null }
}

/** Writes both report forms into [directory], creating it if needed. Returns the files written. */
fun EvalReport.write(directory: File): List<File> {
    directory.mkdirs()
    val stem = "${runner}_$corpus"
    val jsonFile = File(directory, "$stem.json")
    val markdownFile = File(directory, "$stem.md")
    jsonFile.writeText(REPORT_JSON.encodeToString(this))
    markdownFile.writeText(toMarkdown())
    return listOf(jsonFile, markdownFile)
}

/**
 * **Both forms, because they answer different questions.**
 *
 * The JSON is for a machine: it is the artifact a later run is diffed against, and it carries every item so
 * a regression can be traced to one file. The Markdown is for a person reading a pull request, where a table
 * of means is what the review is actually about.
 *
 * JSON is pretty-printed on purpose. A report is reviewed as a diff, and a single-line JSON blob makes the
 * diff unreadable — which is how a number changes without anybody noticing.
 */
private val REPORT_JSON = Json {
    prettyPrint = true
    encodeDefaults = true
}

/** The Markdown form: a means table, then a per-item table when there is more than one item. */
fun EvalReport.toMarkdown(): String = buildString {
    appendLine("# Eval: $runner")
    appendLine()
    appendLine("| | |")
    appendLine("|---|---|")
    appendLine("| Corpus | `$corpus` |")
    appendLine("| Corpus licence | $corpusLicence |")
    appendLine("| Items | ${items.size}${if (failures > 0) " ($failures failed)" else ""} |")
    engineVersions.toSortedMap().forEach { (key, value) -> appendLine("| $key | $value |") }
    appendLine()

    if (means.isEmpty()) {
        appendLine("No metrics were produced, so no means are reported.")
        // Said plainly rather than printed as a table of zeros. A zero and an absence look identical in a
        // table, and only one of them means the engine measured badly.
        appendLine()
    } else {
        appendLine("## Means")
        appendLine()
        appendLine("| Metric | Mean |")
        appendLine("|---|---|")
        means.forEach { (metric, value) -> appendLine("| `$metric` | ${"%.4f".format(value)} |") }
        appendLine()
    }

    appendLine("## Items")
    appendLine()
    if (items.isEmpty()) {
        appendLine(
            "The corpus is empty. **This is not a pass** — a manifest with no items measures nothing, " +
                "and the same failure mode has already produced six gates in this project that were green while " +
                "checking nothing.",
        )
    } else {
        val metrics = items.filter { it.failure == null }.flatMap { it.metrics.keys }.distinct().sorted()
        append("| Item |")
        metrics.forEach { append(" `$it` |") }
        appendLine(" Notes |")
        append("|---|")
        metrics.forEach { append("---|") }
        appendLine("---|")
        items.forEach { item ->
            append("| `${item.path}` |")
            metrics.forEach { metric ->
                val value = item.metrics[metric]
                append(if (value == null) " |" else " ${"%.4f".format(value)} |")
            }
            appendLine(" ${item.failure ?: ""} |")
        }
    }
}
