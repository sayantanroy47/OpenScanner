// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document

/**
 * The one way a format leaves the app (ADR-0014 `Exporter`).
 *
 * Share, save and print all call this, so a new format is a new module and no screen changes. The
 * implementation owns encoding; the caller owns the pages, because only the caller knows whether the
 * pages come from the originals or from the pipeline's renders.
 */
interface Exporter {
    val format: ExportFormat

    /**
     * Produces the artifact.
     *
     * @param pages the pages to write, already selected and ordered by the caller.
     * @param spec the full spec, because a format reads the fields it cares about and ignores the
     *   rest: a ZIP uses no quality, a PDF uses no filename template twice.
     * @param destination absolute path to write, supplied by the caller so this class never decides
     *   where storage lives (ARD 5.2 rule 3: only `core:data` touches storage).
     */
    suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact
}

/**
 * The exporters this build has, keyed by format.
 *
 * A registry rather than a multibinding, for the same reason as `CaptureModeRegistry`: the app has
 * no annotation processor. Adding DOCX or TIFF in v1.1 is one entry in the app's list plus one
 * module.
 */
class ExporterRegistry(private val exporters: List<Exporter>) {
    private val byFormat = exporters.associateBy { it.format }

    init {
        require(byFormat.size == exporters.size) {
            "Two exporters claim the same format: ${exporters.map { it.format }}"
        }
    }

    val available: List<ExportFormat> get() = exporters.map { it.format }

    fun forFormat(format: ExportFormat): Exporter =
        byFormat[format] ?: error("No exporter registered for $format")

    fun supports(format: ExportFormat): Boolean = byFormat.containsKey(format)
}

/** Reads the pages an export needs. Implemented where the renders live, so this module stays pure. */
fun interface PageSource {
    /**
     * Returns the pages of [document] covered by [spec], in order.
     *
     * @param rendered true when the caller wants pipeline renders (the export path from Phase 5) and
     *   false when the originals are acceptable. Until the renderer exists this returns the originals,
     *   which is the honest behaviour rather than a fake render.
     */
    suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage>

    /**
     * A string that changes whenever what an export of [spec] would contain changes: the pages' recipes, and the engines
     * that render them. The export cache is keyed by it, so an edit invalidates exactly the exports it affects. A source
     * whose pages never change returns the empty string.
     */
    suspend fun contentKey(document: Document, spec: ExportSpec): String = ""
}
