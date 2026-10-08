// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.tools.eval

import kotlinx.serialization.Serializable
import java.io.File

/**
 * A thing an eval can measure (M1 plan 1.1-22).
 *
 * **This interface is the whole harness's seam.** The harness reads files and writes reports; a runner is
 * whatever a later phase implements — a page detector, an orientation classifier, an OCR engine. Keeping the
 * seam here rather than in the app is what lets a runner be swapped without the harness knowing, and what
 * lets the harness be tested with no model at all.
 *
 * ## Why `Runner` returns a map of numbers rather than a typed result
 *
 * A detector's useful number is an IoU, an OCR's is a character error rate, an orientation classifier's is
 * an accuracy — and a typed result would have to name all three before any of them exists. A runner reports
 * the **named scalars** its metric produces, and the report prints them beside the corpus's own numbers so a
 * reader can see the comparison rather than a verdict this harness is not qualified to give.
 *
 * The harness deliberately does **not** decide pass or fail. A threshold is a product decision that moves
 * with the phase, and baking one in here would make every eval a hard-coded opinion. What it does is make
 * the number reproducible and comparable, which is the part that is worth automating.
 */
interface Runner {
    /** A name for the report, e.g. `detector-iou`. One runner may be measured against several corpora. */
    val name: String

    /**
     * Runs against one item and returns the numbers worth recording.
     *
     * @param image the item's file, already verified against the manifest's hash — a runner may assume it is
     *   the bytes the manifest describes, which is why `verify` runs before any runner does.
     * @param item the item's manifest entry, so a runner can compare against `expectations`.
     */
    fun run(image: File, item: CorpusItem): Map<String, Double>
}

/**
 * The scalars a runner produced for one item, kept in manifest order.
 *
 * Order matters and is not incidental: a report whose rows reorder between runs cannot be diffed, and a
 * diff is how a reader sees that a number moved.
 *
 * `@Serializable` because this is written into the JSON report. It is declared here rather than in
 * `Report.kt` because it is the runner's return shape and the report is only one of its destinations — and
 * `Map<String, Double>` is serialisable as it stands, which is what keeps the metric set open.
 */
@Serializable
data class ItemResult(
    val path: String,
    val metrics: Map<String, Double>,
    /** Set when the runner threw. A harness that stops at the first exception reports nothing at all. */
    val failure: String? = null,
)
