// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.FolderId
import app.openscanner.engine.ocr.OcrText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import kotlin.time.Clock

/**
 * Writes the whole library into a folder the person chose, in formats any app can read (FR-LIB-019).
 *
 * Every document gets its own folder, `<title> (<short id>)`, holding its PDF, its page pictures, its text and its `document.json`.
 * At the top of the folder go `library.json` and `library.csv` (one entry or row per document) and a `README.txt` that explains
 * the layout. The PDF of a scan is made by the app's own PDF exporter, so it is the same file the share sheet sends; a PDF
 * document is copied as it is. The page pictures are the stored originals, byte for byte. The text is the recorded OCR, with
 * [OcrText.PAGE_SEPARATOR] between pages.
 *
 * Trashed documents are not exported: the library's live list excludes them. The export is written in one pass and is not
 * incremental. A document that cannot be written is left out and named in the outcome; the rest carry on.
 */
class LibraryExporter(
    private val context: Context,
    private val repository: DocumentRepository,
    private val folders: FolderRepository,
    private val tags: TagRepository,
    private val fields: ExtractedFieldRepository,
    private val ocr: OcrJob,
    private val exports: ExportDocument,
    private val dispatchers: AppDispatchers,
) {
    /** Exports the library into the folder [tree] names. [onProgress] is told `(documents done, documents in all)`. */
    suspend fun export(tree: Uri, onProgress: suspend (Int, Int) -> Unit): LibraryExportOutcome = withContext(dispatchers.io) {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // Everything this export makes at the top of the folder, so a stopped export takes it away again (R12b-014). Nothing the
        // folder held before is in it.
        val created = ArrayList<Uri>()
        try {
            exportInto(root, created, onProgress)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { removeAll(created) }
            throw cancelled
        }
    }

    /** The export proper; every entry it makes at the top of [root] is added to [created]. */
    private suspend fun exportInto(
        root: Uri,
        created: MutableList<Uri>,
        onProgress: suspend (Int, Int) -> Unit,
    ): LibraryExportOutcome {
        val resolver = context.contentResolver
        val documents = repository.observeLive().first().filterNot { it.isTrashed }
        val jsonUri = createFile(root, "library.json", "application/json")?.also { created += it }
        val json = jsonUri?.let { resolver.openOutputStream(it) } ?: error("library.json could not be created")
        val csvUri = createFile(root, "library.csv", "text/csv")?.also { created += it }
        val csv = csvUri?.let { resolver.openOutputStream(it) } ?: run {
            json.close()
            error("library.csv could not be created")
        }
        val exportedOn = Clock.System.now().toString()
        writeText(root, "README.txt", "text/plain", readme(documents.size, exportedOn), created)

        val names = UniqueNames()
        val failed = ArrayList<String>()
        var written = 0
        val jsonWriter = OutputStreamWriter(json, StandardCharsets.UTF_8)
        val csvWriter = OutputStreamWriter(csv, StandardCharsets.UTF_8)
        jsonWriter.use { jsonOut ->
            csvWriter.use { csvOut ->
                jsonOut.write("[\n")
                csvOut.write(LibraryCsv.HEADER + "\r\n")
                documents.forEachIndexed { index, document ->
                    // The copies below block and swallow cancellation, so a stop is honoured between documents, not only at the next suspension.
                    currentCoroutineContext().ensureActive()
                    val record = writeDocument(root, document, names, created)
                    if (record == null) {
                        failed += document.title
                    } else {
                        if (written > 0) jsonOut.write(",\n")
                        jsonOut.write(LibraryJson.element(record))
                        csvOut.write(LibraryCsv.row(record))
                        written++
                    }
                    onProgress(index + 1, documents.size)
                }
                jsonOut.write("\n]\n")
            }
        }
        OsLog.i("Export", "library: $written documents written, ${failed.size} left out")
        return LibraryExportOutcome(documents = written, skipped = failed.size, names = failed.take(MAX_NAMES))
    }

    /** Removes what a stopped export made, newest first (a document's folder goes with what it holds), where the provider allows it. */
    private fun removeAll(created: List<Uri>) {
        var left = 0
        for (uri in created.asReversed()) {
            if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false) != true) left++
        }
        OsLog.i("Export", "library export stopped: ${created.size - left} entries removed, $left left in the folder")
    }

    /**
     * Writes one document's folder and returns its record. A document is in the export whole or not at all: when any part of it
     * cannot be written, or making it throws, its folder is removed and null is returned, so the export names it and the rest carry on.
     */
    private suspend fun writeDocument(
        root: Uri,
        document: Document,
        names: UniqueNames,
        created: MutableList<Uri>,
    ): LibraryRecord? {
        val shortId = document.id.value.take(SHORT_ID)
        val base = SafeFileNames.clean(document.title, fallback = DEFAULT_TITLE)
        val folderName = names.unique(SafeFileNames.clean("$base ($shortId)"))
        val dir = createDirectory(root, folderName) ?: return null
        created += dir
        val record = try {
            writeParts(dir, document, base)
        } catch (cancelled: CancellationException) {
            removeFolder(dir)
            created.remove(dir)
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w("Export", "a document was left out: ${failure::class.simpleName}")
            null
        }
        if (record == null) {
            removeFolder(dir)
            created.remove(dir)
        }
        return record
    }

    /** The parts of one document, written into [dir]; null as soon as one of them cannot be written. */
    private suspend fun writeParts(dir: Uri, document: Document, base: String): LibraryRecord? {
        val pages = if (document.kind == DocumentKind.SCAN) repository.pages(document.id).sortedBy { it.index } else emptyList()

        val pdfWritten = if (document.kind == DocumentKind.PDF) {
            val source = repository.pdfFile(document.id) ?: return null
            copyFile(dir, SafeFileNames.withExtension(base, "pdf"), "application/pdf", source)
        } else {
            val made = exports.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return null
            copyFile(dir, SafeFileNames.withExtension(base, "pdf"), "application/pdf", File(made.path))
        }
        if (!pdfWritten) return null

        if (pages.isNotEmpty()) {
            val pageDir = createDirectory(dir, "pages") ?: return null
            val allCopied = pages.mapIndexed { index, page ->
                copyFile(pageDir, "page-%03d.jpg".format(index + 1), "image/jpeg", File(page.originalPath))
            }.all { it }
            if (!allCopied) return null
        }

        val results = pages.mapIndexedNotNull { index, page -> ocr.readRecorded(page)?.let { index to it } }
        val text = OcrText.ofDocument(results.map { it.second })
        if (!writeText(dir, SafeFileNames.withExtension(base, "txt"), "text/plain", text)) return null

        val record = LibraryRecord(
            id = document.id.value,
            title = document.title,
            created = document.createdAt.toString(),
            updated = document.updatedAt.toString(),
            folder = folderPath(document),
            tags = tags.observeOf(document.id).first().map { it.name },
            color = document.color?.name,
            pinned = document.pinned,
            kind = if (document.kind == DocumentKind.PDF) "pdf" else "scan",
            pages = document.pageCount,
            documentType = document.docType.id,
            fields = fields.get(document.id).associate { it.field.name.lowercase() to it.value }.toSortedMap(),
            ocr = results.map { (index, result) -> OcrPageText(page = index + 1, text = OcrText.of(result)) },
        )
        return if (writeText(dir, "document.json", "application/json", LibraryJson.document(record))) record else null
    }

    /** Removes a document's folder that could not be finished, where the provider allows it. */
    private fun removeFolder(dir: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, dir) }
    }

    /** The folders the document sits in, from the top down, joined with `/`; null at the top level. */
    private suspend fun folderPath(document: Document): String? {
        val folder: FolderId = document.folder ?: return null
        return folders.breadcrumb(folder).joinToString("/") { it.name }.ifEmpty { null }
    }

    private fun createDirectory(parent: Uri, name: String): Uri? = runCatching {
        DocumentsContract.createDocument(context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
    }.getOrNull()

    private fun createFile(parent: Uri, name: String, mime: String): Uri? = runCatching {
        DocumentsContract.createDocument(context.contentResolver, parent, mime, name)
    }.getOrNull()

    private fun copyFile(parent: Uri, name: String, mime: String, source: File): Boolean {
        val uri = createFile(parent, name, mime) ?: return false
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out: OutputStream ->
                source.inputStream().use { input -> input.copyTo(out) }
            } != null
        }.getOrDefault(false)
    }

    private fun writeText(parent: Uri, name: String, mime: String, text: String, created: MutableList<Uri>? = null): Boolean {
        val uri = createFile(parent, name, mime) ?: return false
        created?.add(uri)
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(text.toByteArray(StandardCharsets.UTF_8))
            } != null
        }.getOrDefault(false)
    }

    private fun readme(documents: Int, exportedOn: String): String =
        context.getString(R.string.os_feature_migration_impl_readme, documents, exportedOn)

    /** Names handed out in one folder, each different from the ones before it whatever the case. */
    private class UniqueNames {
        private val taken = HashSet<String>()

        fun unique(name: String): String {
            var candidate = name
            var counter = 2
            while (!taken.add(candidate.lowercase())) {
                candidate = SafeFileNames.withCounter(name, counter++)
            }
            return candidate
        }
    }

    private companion object {
        const val SHORT_ID = 8
        const val MAX_NAMES = 100
        const val DEFAULT_TITLE = "Untitled"
    }
}
