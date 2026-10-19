// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.Document
import app.openscanner.engine.ocr.table.Table
import app.openscanner.engine.office.Cell
import app.openscanner.engine.office.CsvWriter
import app.openscanner.engine.office.Merge
import app.openscanner.engine.office.Sheet
import app.openscanner.engine.office.XlsxWriter
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Tables out as a spreadsheet or as CSV (M1 1.22-03, FR-CNV-005): one of [ExportFormat.XLSX] or [ExportFormat.CSV].
 *
 * The input is not the page pictures but the **cells**, as the person last saw them in the table view (their corrections
 * included): [tablesOf] gives a page's tables. A document with no table has nothing to put in a sheet, and says so
 * (`export_no_tables`) rather than writing an empty file.
 *
 * - **XLSX**: every table is a sheet ("Table 1", "Table 2", ...), in page order, in one workbook. A plain number is written as a
 *   number so a spreadsheet can add it up; "007", "+44 20" and "12/03" stay as typed ([Cell.infer]). The bytes are the same for
 *   the same tables whenever and wherever they are written.
 * - **CSV** (RFC 4180, UTF-8): one table is one file. Several tables are one file each in a folder, as several pages are for JPG,
 *   because a CSV has no way to hold two tables. [bom] puts the byte order mark in front, for Excel on Windows.
 */
class TableExporter(
    override val format: ExportFormat,
    private val dispatchers: AppDispatchers,
    private val bom: Boolean = false,
    /** The tables recorded for page [pageIndex] of [document], in order; empty when it has none. */
    private val tablesOf: suspend (document: Document, pageIndex: Int) -> List<Table>,
) : Exporter {
    init {
        require(format == ExportFormat.XLSX || format == ExportFormat.CSV) {
            "A table is written as XLSX or CSV, not $format"
        }
    }

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        val tables = pages.flatMap { page -> tablesOf(document, page.index) }.filter { it.rows > 0 && it.columns > 0 }
        if (tables.isEmpty()) throw ExportException("export_no_tables")

        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        val target = File(destination)
        target.parentFile?.mkdirs()
        if (format == ExportFormat.XLSX) {
            val sheets = tables.mapIndexed { i, table ->
                Sheet(
                    "Table ${i + 1}",
                    table.grid().map { row -> row.map(Cell::infer) },
                    merges = table.spans.map {
                        Merge(
                            it.row, it.column, it.row + it.rowSpan - 1,
                            it.column + it.columnSpan - 1,
                        )
                    },
                )
            }
            writeAtomically(target, XlsxWriter.write(sheets))
            artifact(target.absolutePath, target.length(), FilenameTemplate.withExtension(stem, format))
        } else if (tables.size == 1) {
            writeAtomically(target, CsvWriter.bytes(tables.single().grid(), bom))
            artifact(target.absolutePath, target.length(), FilenameTemplate.withExtension(stem, format))
        } else {
            AtomicDirectory.write(target) { staging ->
                tables.forEachIndexed { i, table ->
                    val name = "${stem}_${(i + 1).toString().padStart(3, '0')}.csv"
                    File(staging, name).writeBytes(CsvWriter.bytes(table.grid(), bom))
                }
            }
            artifact(target.absolutePath, target.listFiles().orEmpty().sumOf { it.length() }, stem)
        }
    }

    private fun artifact(path: String, size: Long, name: String) = ExportArtifact(
        path = path,
        format = format,
        mimeType = format.mimeType,
        sizeBytes = size,
        displayName = name,
    )

    /** The same tmp-then-rename discipline the rest of the app uses (ARD 7.5). */
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
            }
        }
    }
}
