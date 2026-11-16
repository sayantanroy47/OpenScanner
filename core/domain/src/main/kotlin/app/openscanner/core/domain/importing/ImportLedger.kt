// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * What an import has done so far, written beside its staged files as it goes (R02-011), so a run that is stopped and run again
 * carries on where it stopped instead of starting over.
 *
 * WorkManager runs an import again after the system stopped it (a quota, the time limit) and after the process died. The first run
 * deleted every staged file in a `finally`, so the second found nothing and said every file had failed; after a process death the
 * `finally` never ran, so the second run imported every file again, into a second document. Now each file is deleted as soon as it
 * is handled, and this ledger says, for each file, that it was handled, which document the pictures go into, how far a PDF drawn
 * into a scan got, and what was made and what failed, so the outcome of the last run is the outcome of the whole import.
 *
 * A step that adds a page first writes its intent ([intend]); a run that finds an intent with no record after it looks for the page
 * at the end of the document before adding it again, which closes the gap between the page's row and the line that records it.
 *
 * One line per fact, appended and synced: a run killed half way through a line leaves a line that does not parse, which is skipped.
 */
internal class ImportLedger private constructor(private val file: File?) {
    /** True when an earlier run of the same import left this ledger: this run is a retry. */
    var resumed: Boolean = false
        private set

    /** The id of the document the pictures go into: written before the document is created, for the reason [openedFor] gives. */
    var gallery: DocumentId? = null
        private set

    private val done = HashSet<Int>()
    private val intents = HashSet<Pair<Int, Int>>()
    private val opened = HashMap<Int, DocumentId>()
    private val pagesDone = HashMap<Int, Int>()

    /** The documents given pages or made, in the order they were first touched; PDF documents among them are in [pdfDocuments]. */
    val touched = LinkedHashSet<DocumentId>()
    val pdfDocuments = LinkedHashSet<DocumentId>()
    private val pdfPages = HashMap<DocumentId, Int>()
    private val pages = LinkedHashSet<PageId>()

    /** The pages made from pictures, whose crop the import screen asks the person to check. */
    val checkPages = LinkedHashSet<PageId>()

    /** What could not be imported, by the name the person knows it by, over every run of this import. */
    val failed = ArrayList<String>()

    /** The files among [failed] that a password protects: named, so the screen can say why they were left out (DT2-022). */
    val protectedNames = ArrayList<String>()

    /** How many pages are in the library from this import: pages added, and the pages of the PDFs kept as they are. */
    val imported: Int get() = pages.size + pdfPages.values.sum()

    fun isDone(fileIndex: Int): Boolean = fileIndex in done

    fun intended(fileIndex: Int, page: Int): Boolean = (fileIndex to page) in intents

    /**
     * The id chosen for the document file [fileIndex] makes (a PDF drawn into a scan, or a PDF kept as it is). It is written before the
     * document is created, so a run stopped in between finds the same id and creates it, or finds it already made, never a second one.
     */
    fun openedFor(fileIndex: Int): DocumentId? = opened[fileIndex]

    /** How many pages of a PDF drawn into a scan are handled, so a retry starts after them. */
    fun pagesDoneOf(fileIndex: Int): Int = pagesDone[fileIndex] ?: 0

    fun planGallery(id: DocumentId) {
        gallery = id
        append("G", id.value)
    }

    fun intend(fileIndex: Int, page: Int) {
        intents += fileIndex to page
        append("I", "$fileIndex", "$page")
    }

    fun opened(fileIndex: Int, id: DocumentId) {
        opened[fileIndex] = id
        append("O", "$fileIndex", id.value)
    }

    fun pageDone(fileIndex: Int, next: Int) {
        pagesDone[fileIndex] = next
        append("S", "$fileIndex", "$next")
    }

    /** A page added to scan [document]; [check] when it is a picture whose crop the person is asked to look at. */
    fun added(document: DocumentId, page: PageId, check: Boolean) {
        touch(document)
        if (pages.add(page)) append("A", page.value)
        if (check && checkPages.add(page)) append("K", page.value)
    }

    /** A PDF kept as the PDF document [id] of [pageCount] pages. */
    fun keptPdf(id: DocumentId, pageCount: Int) {
        touch(id)
        pdfDocuments += id
        if (pdfPages.put(id, pageCount) == null) append("P", id.value, "$pageCount")
    }

    fun failed(name: String) {
        val clean = name.replace('\n', ' ').replace('\r', ' ')
        failed += clean
        append("F", clean)
    }

    /** A file [failed] names as protected by a password: the same failure, with its reason kept. */
    fun protectedName(name: String) {
        val clean = name.replace('\n', ' ').replace('\r', ' ')
        protectedNames += clean
        append("L", clean)
    }

    /** The file at [fileIndex] is handled, whatever came of it; its staged copy can go. */
    fun done(fileIndex: Int) {
        if (done.add(fileIndex)) append("D", "$fileIndex")
    }

    /** Asks the pipeline for every scan that gained pages, in this run or an earlier one; a PDF document has none for it to read. */
    fun queue(requester: ProcessingRequester) {
        touched.filter { it !in pdfDocuments }.forEach { requester.request(it) }
    }

    /** The import is over: nothing will run it again. */
    fun delete() {
        file?.delete()
    }

    private fun touch(id: DocumentId) {
        if (touched.add(id)) append("T", id.value)
    }

    private fun append(vararg parts: String) {
        val target = file ?: return
        try {
            FileOutputStream(target, true).use { out ->
                out.write((parts.joinToString(" ") + "\n").toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        } catch (failure: IOException) {
            // The import goes on; only a retry of it would know less.
            OsLog.w("Import", "ledger not written: ${failure.javaClass.simpleName}")
        }
    }

    private fun read(lines: List<String>) {
        for (line in lines.drop(1)) {
            val parts = line.split(' ', limit = 3)
            val kind = parts.getOrNull(0) ?: continue
            val a = parts.getOrNull(1) ?: continue
            val b = parts.getOrNull(2)
            when (kind) {
                "G" -> gallery = DocumentId(a)

                "I" -> b?.toIntOrNull()?.let { page -> a.toIntOrNull()?.let { intents += it to page } }

                "O" -> if (b != null) a.toIntOrNull()?.let { opened[it] = DocumentId(b) }

                "S" -> b?.toIntOrNull()?.let { next -> a.toIntOrNull()?.let { pagesDone[it] = next } }

                "T" -> touched += DocumentId(a)

                "A" -> pages += PageId(a)

                "K" -> checkPages += PageId(a)

                "P" -> b?.toIntOrNull()?.let { count ->
                    pdfDocuments += DocumentId(a)
                    pdfPages[DocumentId(a)] = count
                }

                // The name is the rest of the line, spaces and all.
                "F" -> failed += line.substring(2)

                "L" -> protectedNames += line.substring(2)

                "D" -> a.toIntOrNull()?.let { done += it }
            }
        }
    }

    companion object {
        private const val HEADER = "OSIMPORT 1"

        /** The ledger of [request], beside its first staged file; null for a request with no files, which has nothing to resume. */
        fun fileFor(request: ImportRequest): File? {
            val first = request.files.firstOrNull()?.file ?: return null
            val folder = first.absoluteFile.parentFile ?: return null
            // Named after the request's files, so two imports staged into one folder never read each other's ledger.
            val key = request.files.joinToString("\n") { it.file.absolutePath }.hashCode()
            return File(folder, ".import-%08x-%d.ledger".format(key, request.files.size))
        }

        /** The ledger an earlier run of [request] left, or a new one. */
        fun open(request: ImportRequest): ImportLedger {
            val file = fileFor(request) ?: return ImportLedger(null)
            val ledger = ImportLedger(file)
            val lines = if (file.isFile) runCatching { file.readLines(Charsets.UTF_8) }.getOrNull().orEmpty() else emptyList()
            if (lines.firstOrNull() == HEADER) {
                ledger.read(lines)
                ledger.resumed = true
            } else {
                runCatching { file.writeText(HEADER + "\n", Charsets.UTF_8) }
            }
            return ledger
        }
    }
}
