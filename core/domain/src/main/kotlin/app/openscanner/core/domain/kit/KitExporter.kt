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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What one kit export made: the archive, how many documents went into it, and which lines could not go (FR-LIB-017).
 *
 * [skipped] are the labels of lines with no live document in them; [overCap] are the labels of lines whose document could not be fitted under
 * its cap even at the smallest setting; that line is still included, at the smallest size the app could make, and the person is told.
 */
data class KitExport(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val included: Int,
    val skipped: List<String>,
    val overCap: List<String>,
)

/**
 * Exports an application kit as one ZIP of PDFs, one per line, in checklist order (FR-LIB-017).
 *
 * Each line's document is exported through [ExportDocument] with the line's own cap, or the kit's cap, so "Fit under X" works per item:
 * a passport photo can be held to 200 KB while the passport pages are held to 2 MB. The ZIP keeps the lines as separate files, which the
 * requirement allows ("one ordered PDF or separate files"); a single merged PDF is not built, because the engine has no PDF merge.
 *
 * A line whose document was trashed or removed is skipped and named in the result, rather than failing the export: the person sees what is
 * missing and can fill it in.
 */
class KitExporter(
    private val kits: KitRepository,
    private val documents: DocumentRepository,
    private val exports: ExportDocument,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
) {
    /** Builds the kit's ZIP. Fails with [OsError.NotFound] for a missing kit, and [OsError.Failed] when no line has a document. */
    suspend fun export(kit: KitId, name: String, defaultCap: Long?): OsResult<KitExport> = withContext(dispatchers.io) {
        val items = kits.items(kit)
        if (items.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_kit_empty"))

        val entries = ArrayList<Pair<String, File>>()
        val skipped = ArrayList<String>()
        val overCap = ArrayList<String>()
        items.forEachIndexed { index, item ->
            val built = buildLine(item, index, defaultCap)
            when (built) {
                is LineResult.Built -> {
                    entries += built.entries
                    if (built.overCap) overCap += item.label
                }

                LineResult.Missing -> skipped += item.label
            }
        }
        if (entries.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_kit_nothing_to_export"))

        val displayName = FilenameTemplate.withExtension(FilenameTemplate.sanitise(name), ExportFormat.ZIP)
        runCatching {
            val target = fileStore.exportFile("kit_${kit.value}", "zip")
            writeZip(target, entries)
            KitExport(
                path = target.absolutePath,
                displayName = displayName,
                sizeBytes = target.length(),
                included = items.size - skipped.size,
                skipped = skipped,
                overCap = overCap,
            )
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_kit_export", it)) })
    }

    private suspend fun buildLine(item: KitItem, index: Int, defaultCap: Long?): LineResult {
        val documentId = item.documentId ?: return LineResult.Missing
        val document = documents.document(documentId)?.takeUnless { it.isTrashed } ?: return LineResult.Missing
        val cap = item.capBytes ?: defaultCap
        val artifact = exports.export(document, ExportSpec(format = ExportFormat.PDF, maxBytes = cap)).getOrNull()
            ?: return LineResult.Missing
        val produced = File(artifact.path)
        val files = if (produced.isDirectory) {
            produced.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }
        } else {
            listOf(produced)
        }
        val base = FilenameTemplate.sanitise(document.title)
        val named = files.mapIndexed { part, file ->
            val label = if (files.size == 1) base else "$base (${part + 1} of ${files.size})"
            entryName(index, label) to file
        }
        val over = cap != null && artifact.missedCap
        return LineResult.Built(named, over)
    }

    private sealed interface LineResult {
        class Built(val entries: List<Pair<String, File>>, val overCap: Boolean) : LineResult

        data object Missing : LineResult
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
        fun entryName(index: Int, label: String): String = "%02d %s.%s".format(index + 1, label, ExportFormat.PDF.extension)
    }
}
