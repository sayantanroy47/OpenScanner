// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.kit

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** How a kit is exported (FR-LIB-017): one ordered PDF with a bookmark per line, or a ZIP of PDFs, one per line. */
enum class KitExportMode {
    /** One PDF: the lines in checklist order, each line's first page bookmarked with the line's label. */
    MERGED_PDF,

    /** A ZIP of PDFs, one file per line, named by checklist position. */
    ZIP,
}

/**
 * What one kit export made: the file, how many lines went into it, and which lines could not go (FR-LIB-017).
 *
 * [skipped] are the labels of lines with no live document in them; [overCap] are the labels of lines whose document could not be fitted under
 * its cap even at the smallest setting; that line is still included, at the smallest size the app could make, and the person is told. [mode]
 * says which kind of file [path] is, so the share sheet can be given the right type.
 */
data class KitExport(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val included: Int,
    val skipped: List<String>,
    val overCap: List<String>,
    val mode: KitExportMode,
)

/**
 * Exports an application kit (FR-LIB-017), either as one ordered PDF or as a ZIP of PDFs, one per line in checklist order.
 *
 * Each line's document is exported through [ExportDocument] with the line's own cap, or the kit's cap, so "Fit under X" works per item:
 * a passport photo can be held to 200 KB while the passport pages are held to 2 MB. A line whose document is cut into parts to fit its cap
 * contributes all its parts, in order.
 *
 * In [KitExportMode.MERGED_PDF] the line PDFs are concatenated, in checklist order, by the PDF editor's file-level merge into the kit's
 * single PDF, without creating a library document. Each line gets one bookmark at its first page, labelled with the line's label, so the
 * outline reads as the checklist. In [KitExportMode.ZIP] the lines stay as separate files in the archive, which the requirement allows
 * ("one ordered PDF or separate files").
 *
 * A line whose document was trashed or removed is skipped and named in the result, rather than failing the export: the person sees what is
 * missing and can fill it in. An export with no line left to write fails.
 */
class KitExporter(
    private val kits: KitRepository,
    private val documents: DocumentRepository,
    private val exports: ExportDocument,
    private val fileStore: FileStore,
    private val editor: PdfEditor,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Builds the kit as [mode] asks. Fails with [OsError.Failed] `error_kit_empty` for a kit with no lines, and with
     * `error_kit_nothing_to_export` when no line has a document.
     */
    suspend fun export(kit: KitId, name: String, defaultCap: Long?, mode: KitExportMode): OsResult<KitExport> =
        withContext(dispatchers.io) {
            val items = kits.items(kit)
            if (items.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_kit_empty"))

            val lines = ArrayList<BuiltLine>()
            val skipped = ArrayList<String>()
            val overCap = ArrayList<String>()
            items.forEachIndexed { index, item ->
                when (val built = buildLine(item, index, defaultCap)) {
                    is LineResult.Built -> {
                        lines += built.line
                        if (built.line.overCap) overCap += item.label
                    }

                    LineResult.Missing -> {
                        skipped += item.label
                    }
                }
            }
            if (lines.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_kit_nothing_to_export"))

            val base = FilenameTemplate.sanitise(name)
            val format = if (mode == KitExportMode.ZIP) ExportFormat.ZIP else ExportFormat.PDF
            val displayName = FilenameTemplate.withExtension(base, format)
            val target = fileStore.exportFile("kit_${kit.value}", format.extension)
            val written: OsResult<Long> = try {
                when (mode) {
                    KitExportMode.ZIP -> {
                        writeZip(target, lines.flatMap(BuiltLine::entries))
                        OsResult.success(target.length())
                    }

                    KitExportMode.MERGED_PDF -> {
                        mergePdf(target, base, lines)
                    }
                }
            } catch (cancelled: CancellationException) {
                // A cancelled export (the person left the screen) must reach the coroutine that cancelled it, not become a result.
                throw cancelled
            } catch (failure: Throwable) {
                OsResult.failure(OsError.Failed("error_kit_export", failure))
            }

            written.map { size ->
                KitExport(
                    path = target.absolutePath,
                    displayName = displayName,
                    sizeBytes = size,
                    included = lines.size,
                    skipped = skipped,
                    overCap = overCap,
                    mode = mode,
                )
            }
        }

    private suspend fun buildLine(item: KitItem, index: Int, defaultCap: Long?): LineResult {
        val documentId = item.documentId ?: return LineResult.Missing
        val document = documents.document(documentId)?.takeUnless { it.isTrashed } ?: return LineResult.Missing
        val cap = item.capBytes ?: defaultCap
        val artifact = exports.export(document, ExportSpec(format = ExportFormat.PDF, maxBytes = cap)).getOrNull()
            ?: return LineResult.Missing
        val produced = File(artifact.path)
        val files = if (produced.isDirectory) {
            produced.listFiles().orEmpty().filter { it.isFile }.sortedWith(PART_ORDER)
        } else {
            listOf(produced)
        }
        if (files.isEmpty()) return LineResult.Missing
        val over = cap != null && artifact.missedCap
        return LineResult.Built(
            BuiltLine(
                index = index,
                label = item.label,
                base = FilenameTemplate.sanitise(document.title),
                files = files,
                overCap = over,
            ),
        )
    }

    /** A line that made it into the export: its checklist position, its label, and the PDF file or files that answer it, in order. */
    private class BuiltLine(
        val index: Int,
        val label: String,
        val base: String,
        val files: List<File>,
        val overCap: Boolean,
    ) {
        /** The ZIP members of this line: `03 Lease.pdf`, or `03 Lease (2 of 3).pdf` for a part of a split document. */
        fun entries(): List<Pair<String, File>> = files.mapIndexed { part, file ->
            val name = if (files.size == 1) base else "$base (${part + 1} of ${files.size})"
            entryName(index, name) to file
        }
    }

    private sealed interface LineResult {
        class Built(val line: BuiltLine) : LineResult

        data object Missing : LineResult
    }

    /**
     * Concatenates the lines' PDFs, in checklist order, into [target] through the editor's file-level merge. Each line starts with one
     * bookmark, labelled with the line's label, on its first page. Returns the size of the file written.
     */
    private suspend fun mergePdf(target: File, title: String, lines: List<BuiltLine>): OsResult<Long> {
        val sources = ArrayList<PdfSource>()
        val bookmarks = ArrayList<PdfBookmark>()
        var pages = 0
        for (line in lines) {
            val firstPage = pages
            for (file in line.files) {
                val opened = editor.inspect(file.absolutePath, null)
                if (opened !is PdfOpenResult.Opened) return OsResult.failure(OsError.Failed("error_kit_export"))
                val info = opened.info
                if (info.pageCount == 0) continue
                sources += PdfSource(
                    path = file.absolutePath,
                    password = null,
                    pages = (0 until info.pageCount).map { PdfSourcePage(index = it, rotation = info.pages[it].rotation) },
                )
                pages += info.pageCount
            }
            if (pages > firstPage) bookmarks += PdfBookmark(line.label, firstPage, 0)
        }
        if (pages == 0) return OsResult.failure(OsError.Failed("error_kit_nothing_to_export"))

        val assembly = PdfAssembly(destination = target.absolutePath, title = title, sources = sources, bookmarks = bookmarks)
        return when (val written = editor.assemble(assembly)) {
            is PdfWriteResult.Written -> OsResult.success(written.sizeBytes)
            is PdfWriteResult.Failed -> OsResult.failure(OsError.Failed(written.reasonKey, written.cause))
        }
    }

    private fun writeZip(target: File, entries: List<Pair<String, File>>) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        ZipOutputStream(FileOutputStream(temp)).use { zip ->
            entries.forEach { (name, file) ->
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
        if (target.exists()) target.delete()
        check(temp.renameTo(target)) { "kit archive could not be written" }
    }

    companion object {
        /** `03 Passport photo.pdf`: the checklist position keeps the archive in the order the application asks for. */
        fun entryName(index: Int, label: String): String =
            "%02d %s.%s".format(index + 1, FilenameTemplate.sanitise(label), ExportFormat.PDF.extension)

        /** The "(k of N)" part number, read from the last such group so a title that contains one does not win. */
        private val PART_NUMBER = Regex("""\((\d+) of \d+\)""")

        /**
         * Orders the parts of a split document by their part number, so part 10 follows part 9. Sorting by name would put "(10 of 10)"
         * before "(2 of 10)". A file without a part number goes last, by name.
         */
        private val PART_ORDER: Comparator<File> = compareBy<File>(
            { PART_NUMBER.findAllIn(it.name).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE },
            { it.name },
        )
    }
}
