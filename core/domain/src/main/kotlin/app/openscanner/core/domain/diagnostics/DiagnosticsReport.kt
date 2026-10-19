// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.diagnostics

/**
 * What the diagnostics screen shows and a person can send (M1 1.25-02, FR-SEC-012): a few titled lists of plain lines.
 *
 * It is text on purpose. A report that is a tree of objects needs the app to read it; one that is lines can be read by the person
 * who is about to share it, which is the point - nothing in it is a document, a title, a path or a person's words, and they can
 * see that for themselves before it leaves the phone.
 */
data class DiagnosticsReport(
    val sections: List<Section>,
) {
    data class Section(
        val title: String,
        val lines: List<String>,
    )

    /** The whole report as the text that is shared. */
    fun asText(): String = buildString {
        for (section in sections) {
            appendLine("== ${section.title}")
            section.lines.forEach { appendLine(it) }
            appendLine()
        }
    }.trimEnd() + "\n"

    companion object {
        /** The heading of the section that holds the ring log; the screen shows it last and the share keeps it whole. */
        const val LOG = "Log"
    }
}

/** Gathers the report from the parts of the app that know the answers; the app supplies it (M1 1.25-02). */
interface DiagnosticsProvider {
    suspend fun report(): DiagnosticsReport
}
