// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.model.Document
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * An evidence export (M1 1.23-03, FR-SEC-005): a ZIP of the **page originals** and the signed record beside them
 * (`docs/evidence-format.md`).
 *
 * The pages are the originals, byte for byte, under the names the manifest gives them (`pages/page-001.jpg`...), because the
 * hashes in the manifest are of those bytes and a re-encoded or re-cropped page would not match. The record is the four files
 * under `evidence/`: the manifest as signed, the signature, the key and the key's attestation chain. Anyone can check the ZIP
 * with `openssl` and `sha256sum` (the format document says how), or with the app's Verify screen.
 *
 * A document that was never sealed has no record to export, and says so (`export_no_evidence`) rather than packing pages
 * and calling it evidence.
 */
class EvidenceZipExporter(
    private val evidence: EvidenceService,
    private val dispatchers: AppDispatchers,
) : Exporter {
    override val format: ExportFormat = ExportFormat.EVIDENCE

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        val entries = evidence.exportEntries(document.id) ?: throw ExportException("export_no_evidence")
        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        val target = File(destination)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((name, file) in entries) {
                val entry = ZipEntry(name)
                zip.putNextEntry(entry)
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
            }
        }
        ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem + "_evidence", format),
        )
    }
}
