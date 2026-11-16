// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfInspection
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfPageUsage
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RegexQuery
import app.openscanner.engine.pdf.viewer.SearchHit
import app.openscanner.engine.pdf.viewer.reflow.PdfReflow
import app.openscanner.engine.pdf.viewer.reflow.ReflowBlock
import app.openscanner.engine.pdf.viewer.reflow.ReflowHeading
import app.openscanner.engine.pdf.viewer.reflow.headings
import app.openscanner.engine.pdf.viewer.searchRegex
import app.openscanner.engine.pdf.viewer.tables.PdfTable
import app.openscanner.engine.pdf.viewer.tables.PdfTables
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The regular-expression search panel: what was typed, its options, the hits so far and why a pattern is refused, if it is. */
data class RegexUi(
    val pattern: String = "",
    val caseSensitive: Boolean = false,
    val ignoreDiacritics: Boolean = false,
    val hits: List<SearchHit> = emptyList(),
    val running: Boolean = false,
    /** True when the pattern does not compile. The screen says so in words; the compiler's own text is not shown (A7b-019). */
    val invalid: Boolean = false,
    /** True when the search ended early: a page could not be read, or the pattern ran past its time. The hits so far are kept. */
    val stopped: Boolean = false,
)

/** What the tools screens show of a document: the inspector's facts, its embedded files, its reflow and the tools' results. */
data class ViewerToolsUi(
    val loading: Boolean = true,
    val failure: ViewerFailure? = null,
    val inspection: PdfInspection? = null,
    val attachments: List<PdfAttachment> = emptyList(),
    /** What each page uses: its images and fonts (FR-VWR-017). Empty until read. */
    val pageUsage: List<PdfPageUsage> = emptyList(),
    /** True while embedded files are being edited and saved; the list stays as it was until the save is done. */
    val editing: Boolean = false,
    /** True when the last edit did not happen; the document is as it was. The screen says so in its own words. */
    val editFailed: Boolean = false,
    val reflow: List<ReflowBlock> = emptyList(),
    val reflowHeadings: List<ReflowHeading> = emptyList(),
    val reflowReady: Boolean = false,
    /** Reflow text size, as a factor of the body size (1 is the default, the slider runs from 0.8 to 1.8). */
    val reflowTextScale: Float = 1f,
    /** Reflow line spacing, as a factor of the text size (1 is the default, the slider runs from 1 to 2). */
    val reflowLineSpacing: Float = 1.4f,
    val regex: RegexUi = RegexUi(),
    val table: PdfTable? = null,
    val tablePage: Int = -1,
    val tableRect: PdfRect? = null,
    val tableReading: Boolean = false,
    /** True when the selection could not be read into a table (the reading itself failed); the screen says so in its own words. */
    val tableFailed: Boolean = false,
)

/** A file to add to a document's embedded files: its name, its MIME type and its bytes. */
class NewAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

/**
 * The tools of the viewer pro phase (M4 4.4), for one PDF document: its inspector facts, embedded files, per-page usage, reflow
 * text, regular expression search and table selection.
 *
 * It opens its own copy of the document through the engine, because every tool here only reads, except embedded files, which are
 * edited on a working copy and then replace the file (see [editAttachments]). The viewer's copy is the one that is drawn; its
 * layers, safe mode and trim margins are the viewer's to change (see [PdfViewerViewModel]).
 *
 * The copy is not opened for the viewer alone: it is opened when a tool sheet opens ([toolOpened]) and let go when the sheet closes
 * ([toolClosed]), so a second parse of a large file is not kept for a document nobody is using a tool on. The banner's facts (the
 * active content, the embedded files) are read once through [loadBannerFacts], and the copy is closed again straight after.
 */
@AssistedInject
class ViewerToolsViewModel(
    @Assisted private val documentId: DocumentId,
    private val library: ViewerLibrary,
    private val engine: PdfEngine,
    private val dispatchers: AppDispatchers,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ViewerToolsViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ViewerToolsViewModel =
            create(extras.get(DOCUMENT_ID) ?: error("ViewerToolsViewModel needs $DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): ViewerToolsViewModel
    }

    companion object {
        val DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** Reflow text is shown as it is read, a few pages at a time, so a long document does not wait for every page. */
        const val REFLOW_BATCH: Int = 8

        /** The text size and line spacing the sliders allow (FR-VWR-009). */
        const val MIN_TEXT_SCALE: Float = 0.8f
        const val MAX_TEXT_SCALE: Float = 1.8f
        const val MIN_LINE_SPACING: Float = 1f
        const val MAX_LINE_SPACING: Float = 2f

        /** The reason a version snapshot of the PDF records before embedded files are edited. */
        const val SNAPSHOT_REASON_ATTACHMENTS: String = "Embedded files edited"

        /** Hits published to the screen together: a long search with many hits does not copy its list for every hit. */
        private const val SEARCH_BATCH: Int = 32

        /**
         * How long a regular expression search may run for each page before it is stopped. A pattern with nested repetitions can
         * take far longer than a page does; the hits found so far are kept.
         */
        private const val SEARCH_TIMEOUT_PER_PAGE_MS: Long = 2_000L

        /** The least a search may run, whatever the document's length. */
        private const val SEARCH_MIN_TIMEOUT_MS: Long = 20_000L
    }

    private val mutable = MutableStateFlow(ViewerToolsUi())
    val state: StateFlow<ViewerToolsUi> = mutable.asStateFlow()

    /**
     * The copy the tools read, or null while none is open. It is open while a tool sheet is open, or for the moment the banner's
     * facts are read; it is closed exactly once, by whichever of those ends first.
     */
    private var document: PdfDocument? = null

    /**
     * The password the viewer opened the file with, handed over by the screen (see [useOpenPassword]). A protected file the viewer could
     * open must open for the tools too; without it every tool of that file read "loading" for ever (A7a-001).
     */
    private var openPassword: String? = null
    private var searchJob: Job? = null
    private var tableJob: Job? = null
    private var reflowJob: Job? = null
    private var pageUsageJob: Job? = null

    /** A table selection made while the copy is still opening: it is read as soon as the copy is open. */
    private var pendingTable: Pair<Int, PdfRect>? = null

    /** True while a tool sheet is open: the copy is kept for it, and the reads the tools ask for run. */
    private var toolsOpen = false

    /** Set when the reflow or the page usage is asked for: they are read only for a tool that shows them, and not for every open. */
    private var reflowWanted = false
    private var pageUsageWanted = false

    /** Held while the copy is opened, closed or reopened, so a change to the file that arrives meanwhile does not open the document twice. */
    private val opening = Mutex()

    private val noticeClosed = MutableStateFlow(false)

    /**
     * Whether the person closed the active-content notice for this document. Kept here, not in the screen, so it stays closed while the
     * viewer's layers leave and come back (annotate mode, search); the screen's own memory brought it back over a search hit (D3-010).
     */
    val activeContentNoticeClosed: StateFlow<Boolean> = noticeClosed.asStateFlow()

    /** The person closed the active-content notice: it stays closed for this document. */
    fun closeActiveContentNotice() {
        noticeClosed.value = true
    }

    init {
        // The file is replaced under this copy when the viewer or a tool writes it (a signature, a form, a content edit). The copy is
        // read again then, so the search, the reflow and the inspector read the file as it is now.
        viewModelScope.launch { library.fileChanges(documentId).collect { reopen() } }
    }

    public override fun onCleared() {
        searchJob?.cancel()
        tableJob?.cancel()
        reflowJob?.cancel()
        pageUsageJob?.cancel()
        val closing = document
        document = null
        if (closing != null) viewModelScope.launch(NonCancellable) { closing.close() }
        super.onCleared()
    }

    /**
     * Gives the tools the password the viewer opened the file with. A protected file is opened again here with it, when the copy is not
     * open. Also reads the banner's facts, as [loadBannerFacts] does: the screen calls this once for each viewer.
     */
    fun useOpenPassword(password: String?) {
        if (password != null) openPassword = password
        loadBannerFacts()
    }

    /**
     * Reads the banner's facts (the active content and the embedded files) once. The copy is opened for the read and closed again at
     * once, unless a tool sheet is open meanwhile. Nothing is read again while the copy is open.
     */
    fun loadBannerFacts() {
        viewModelScope.launch { opening.withLock { if (document == null) settleWhileLocked() } }
    }

    /** A tool sheet is open: the copy is opened for it, and kept until [toolClosed]. Calling it again for another tool is harmless. */
    fun toolOpened() {
        toolsOpen = true
        viewModelScope.launch { opening.withLock { settleWhileLocked() } }
    }

    /** The tool sheet is closed: the reads of the tools stop and the copy is closed, once. Nothing is closed if a sheet was opened again. */
    fun toolClosed() {
        toolsOpen = false
        viewModelScope.launch {
            opening.withLock {
                if (!toolsOpen) {
                    reflowWanted = false
                    pageUsageWanted = false
                    closeWhileLocked()
                }
            }
        }
    }

    /** Ends a failed open: the tools say so, and a search that was waiting for the document is not left running. */
    private fun openFailed(failure: ViewerFailure) {
        mutable.update {
            it.copy(loading = false, failure = failure, regex = it.regex.copy(running = false))
        }
    }

    /**
     * Makes sure the copy is open, then keeps it while a tool sheet is open and closes it otherwise. The reads a tool asked for start
     * when it is kept. Caller holds [opening].
     */
    private suspend fun settleWhileLocked() {
        val current = document ?: openFileWhileLocked() ?: return
        if (toolsOpen) startWantedReads(current) else closeWhileLocked()
    }

    /** Opens the copy and reads the facts of the file as it is now. Null when it could not be opened, with the failure said. Caller holds [opening]. */
    private suspend fun openFileWhileLocked(): PdfDocument? {
        val file = library.pdfFile(documentId)
        if (file == null) {
            openFailed(ViewerFailure.NOT_FOUND)
            return null
        }
        val opened = try {
            engine.open(PdfSource.FilePath(file), openPassword)
        } catch (refused: PdfOpenException) {
            openFailed(refused.failureFor())
            return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            openFailed(ViewerFailure.UNREADABLE)
            return null
        }
        if (!viewModelScope.isActive) {
            // The tools were left while the file was opening. Nothing would close it now, so it is closed here, once.
            withContext(NonCancellable) { opened.close() }
            return null
        }
        document = opened
        mutable.update { it.copy(loading = false, failure = null) }
        readFacts(opened)
        return opened
    }

    /** The inspector and the embedded files, from the file as it is now. */
    private suspend fun readFacts(opened: PdfDocument) {
        val advanced = opened as? PdfAdvancedDocument ?: return
        val inspection = try {
            advanced.inspection()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            null
        }
        val files = try {
            advanced.attachments()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            emptyList()
        }
        mutable.update { it.copy(inspection = inspection, attachments = files) }
    }

    /**
     * Stops the reads of the tools and closes the copy, if one is open. The results the reads had of that copy are let go with it; the
     * facts stay, since they are read again when the file is. Caller holds [opening].
     */
    private suspend fun closeWhileLocked() {
        reflowJob?.cancel()
        reflowJob = null
        pageUsageJob?.cancel()
        pageUsageJob = null
        tableJob?.cancel()
        tableJob = null
        searchJob?.cancel()
        searchJob = null
        pendingTable = null
        mutable.update {
            it.copy(
                reflow = emptyList(),
                reflowHeadings = emptyList(),
                reflowReady = false,
                pageUsage = emptyList(),
                tableReading = false,
                regex = it.regex.copy(running = false),
            )
        }
        val closing = document ?: return
        document = null
        // Not cancelled with the job that asked for it: the document is closed whatever ends that job.
        withContext(NonCancellable) { closing.close() }
    }

    /**
     * Asks for the reflow text. It is read once a tool that shows it is open, since every page's text is read to make it; a document
     * opened only to be looked at does not read it.
     */
    fun loadReflow() {
        reflowWanted = true
        document?.let { startWantedReads(it) }
    }

    /** Asks for each page's usage, read once the inspector that shows it is open. */
    fun loadPageUsage() {
        pageUsageWanted = true
        document?.let { startWantedReads(it) }
    }

    /**
     * Starts the reads that were asked for and are not running yet, on [opened]: the reflow, the page usage, a table selection made
     * while the copy was opening, and a search typed before it was open. Only called while a tool sheet is open.
     */
    private fun startWantedReads(opened: PdfDocument) {
        if (reflowWanted && !mutable.value.reflowReady && reflowJob == null) reflowJob = viewModelScope.launch { readReflow(opened) }
        if (pageUsageWanted && mutable.value.pageUsage.isEmpty() && pageUsageJob == null) {
            pageUsageJob = viewModelScope.launch { readPageUsage(opened) }
        }
        pendingTable?.let { (page, selection) ->
            pendingTable = null
            startTable(opened, page, selection)
        }
        val regex = mutable.value.regex
        if (regex.pattern.isNotBlank() && searchJob == null) search(regex.pattern, regex.caseSensitive, regex.ignoreDiacritics)
    }

    /** Reads each page's images and fonts, in document order, as the inspector lists them. */
    private suspend fun readPageUsage(opened: PdfDocument) {
        val advanced = opened as? PdfAdvancedDocument ?: return
        val usage = ArrayList<PdfPageUsage>()
        for (page in 0 until opened.pageCount) {
            // A read that a close cancelled stops here, rather than publishing what the closed document left behind.
            currentCoroutineContext().ensureActive()
            val one = try {
                advanced.pageUsage(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                null
            }
            if (one != null) usage += one
        }
        currentCoroutineContext().ensureActive()
        mutable.update { it.copy(pageUsage = usage) }
    }

    /** Reads every page's text into reflow blocks, a batch at a time, then the outline the blocks make. */
    private suspend fun readReflow(opened: PdfDocument) {
        val blocks = ArrayList<ReflowBlock>()
        for (page in 0 until opened.pageCount) {
            currentCoroutineContext().ensureActive()
            // A page whose text cannot be read is empty here; a cancelled read stops the loop (runCatching would have carried on).
            val text = try {
                opened.pageText(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                PdfPageText.EMPTY
            }
            // Building the blocks is work over the whole page's text, so it runs off the main thread; the screen keeps drawing.
            // A page whose text cannot be turned into blocks is empty here: one bad page must not end the reading of the rest.
            val built = try {
                withContext(Dispatchers.Default) { PdfReflow.build(page, text) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                emptyList<ReflowBlock>()
            }
            blocks += built
            val last = page == opened.pageCount - 1
            if ((page + 1) % REFLOW_BATCH == 0 || last) {
                val snapshot = blocks.toList()
                mutable.update { it.copy(reflow = snapshot) }
            }
        }
        val all = blocks.toList()
        mutable.update { it.copy(reflow = all, reflowHeadings = all.headings(), reflowReady = true) }
    }

    fun setReflowTextScale(scale: Float) {
        mutable.update { it.copy(reflowTextScale = scale.coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)) }
    }

    fun setReflowLineSpacing(spacing: Float) {
        mutable.update { it.copy(reflowLineSpacing = spacing.coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING)) }
    }

    /**
     * Searches the pages for a regular expression (FR-VWR-016). A pattern that does not compile says why and finds nothing; a new
     * search cancels the one running, so a pattern still being typed never finishes after the one that replaced it. A search typed
     * before the copy is open is run once it opens.
     */
    fun search(pattern: String, caseSensitive: Boolean, ignoreDiacritics: Boolean) {
        searchJob?.cancel()
        val query = RegexQuery(pattern, caseSensitive, ignoreDiacritics)
        val invalid = pattern.isNotBlank() && query.compile().isFailure
        mutable.update {
            it.copy(
                regex = RegexUi(
                    pattern = pattern,
                    caseSensitive = caseSensitive,
                    ignoreDiacritics = ignoreDiacritics,
                    // A file the tools could not open is not searched, so the search does not wait on a document that will not come (A7a-001).
                    running = pattern.isNotBlank() && !invalid && it.failure == null,
                    invalid = invalid,
                ),
            )
        }
        val doc = document ?: return
        if (pattern.isBlank() || invalid) return
        searchJob = viewModelScope.launch {
            // The hits are published in batches, as the plain search publishes them, and the matching runs off the main thread.
            val batch = ArrayList<SearchHit>()
            var stopped = false
            try {
                withTimeout(searchTimeoutMs(doc.pageCount)) {
                    doc.searchRegex(query).flowOn(Dispatchers.Default).collect { hit ->
                        batch += hit
                        if (batch.size >= SEARCH_BATCH) publishHits(batch)
                    }
                }
            } catch (timedOut: TimeoutCancellationException) {
                stopped = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                // A page that cannot be read ends the search; the hits found before it are kept and the panel says it stopped.
                OsLog.w("ViewerTools", "regex search stopped: ${failed.javaClass.simpleName}")
                stopped = true
            }
            publishHits(batch)
            mutable.update { it.copy(regex = it.regex.copy(running = false, stopped = stopped)) }
        }
    }

    /** Adds the hits in [batch] to the ones on the screen, and empties [batch]. */
    private fun publishHits(batch: MutableList<SearchHit>) {
        if (batch.isEmpty()) return
        val found = batch.toList()
        batch.clear()
        mutable.update { it.copy(regex = it.regex.copy(hits = it.regex.hits + found)) }
    }

    /** How long a search of a document of [pages] pages may run before it is stopped. */
    private fun searchTimeoutMs(pages: Int): Long = maxOf(SEARCH_MIN_TIMEOUT_MS, pages * SEARCH_TIMEOUT_PER_PAGE_MS)

    /**
     * Reads the table in [selection] of [page] (FR-VWR-015). The selection is what the person drew; the table is read from it. While the
     * copy is still opening the selection waits for it.
     */
    fun selectTable(page: Int, selection: PdfRect) {
        tableJob?.cancel()
        mutable.update { it.copy(tableReading = true, tablePage = page, tableRect = selection, tableFailed = false) }
        val doc = document
        if (doc == null) pendingTable = page to selection else startTable(doc, page, selection)
    }

    /** Reads the table in [selection] of [page] from [doc], off the main thread. */
    private fun startTable(doc: PdfDocument, page: Int, selection: PdfRect) {
        tableJob = viewModelScope.launch {
            val text = try {
                doc.pageText(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                PdfPageText.EMPTY
            }
            // Finding the table is work over every character of the page, so it runs off the main thread. A failure to find it is
            // said as a failure: an empty table would read as "no text in the selection", which is not what happened.
            val table = try {
                withContext(dispatchers.default) { PdfTables.detect(text, selection) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                OsLog.w("ViewerTools", "table read failed: ${failed.javaClass.simpleName}")
                null
            }
            mutable.update { it.copy(table = table ?: PdfTable(emptyList()), tableReading = false, tableFailed = table == null) }
        }
    }

    fun clearTable() {
        tableJob?.cancel()
        pendingTable = null
        mutable.update { it.copy(table = null, tablePage = -1, tableRect = null, tableReading = false, tableFailed = false) }
    }

    /** The bytes of embedded file [index], for saving it (FR-VWR-014). Null when they cannot be read. */
    suspend fun attachmentBytes(index: Int): ByteArray? {
        val advanced = document as? PdfAdvancedDocument ?: return null
        return runCatching { advanced.attachmentBytes(index) }.getOrNull()
    }

    /**
     * Adds and removes embedded files (FR-VWR-014), all or nothing. The file is first kept as a version; the edits are made to a
     * working copy and saved as an incremental update; the copy then replaces the original atomically and the document is opened
     * again. A failure at any step leaves the original as it was. [deletions] are indices in the current list.
     */
    suspend fun editAttachments(additions: List<NewAttachment>, deletions: Set<Int>): Boolean {
        if (additions.isEmpty() && deletions.isEmpty()) return true
        mutable.update { it.copy(editing = true, editFailed = false) }
        // Highest first: removing a file shifts the files after it, so the indices still to remove are the ones the list showed.
        val removedIndices = deletions.sortedDescending()
        var saved = false
        try {
            saved = saveEdits(additions, removedIndices)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A failure of the engine or the library is a save that did not happen: the original stays, and the screen says so.
            OsLog.w("ViewerTools", "attachment edit failed: ${failed.javaClass.simpleName}")
        } finally {
            // However the edit ends, the screen stops saying it is saving; an unfinished edit must not leave the file tools locked.
            mutable.update { it.copy(editing = false, editFailed = !saved) }
        }
        if (saved) reopen()
        return saved
    }

    private suspend fun saveEdits(additions: List<NewAttachment>, removedIndices: List<Int>): Boolean {
        if (!library.snapshotPdf(documentId, SNAPSHOT_REASON_ATTACHMENTS)) return false
        val copy = library.editCopy(documentId) ?: return false
        var kept = false
        try {
            val replaced = try {
                val opened = engine.open(PdfSource.FilePath(copy), openPassword)
                try {
                    val editor = opened as? PdfAdvancedDocument
                    editor != null && applyEdits(editor, additions, removedIndices) && editor.saveEditsInPlace()
                } finally {
                    opened.close()
                }
            } catch (refused: PdfOpenException) {
                false
            }
            if (!replaced) return false
            // The library keeps the original when the replacement fails. The working copy is ours to remove unless it became the file.
            kept = library.replacePdf(documentId, copy, document?.pageCount ?: 0)
            return kept
        } finally {
            if (!kept) withContext(NonCancellable) { library.discardEditCopy(copy) }
        }
    }

    /** Removes each file at the given index, highest first, then adds the new ones. */
    private suspend fun applyEdits(editor: PdfAdvancedDocument, additions: List<NewAttachment>, removedIndices: List<Int>): Boolean {
        for (index in removedIndices) {
            if (!editor.deleteAttachment(index)) return false
        }
        for (added in additions) {
            if (!editor.addAttachment(added.name, added.mimeType, added.bytes)) return false
        }
        return true
    }

    /** The copy is read again after the file was replaced: closed, then opened again if a tool sheet is open, else read for the banner. */
    private suspend fun reopen() = opening.withLock {
        closeWhileLocked()
        settleWhileLocked()
    }
}

/** The viewer's failure for a refused open, as the tools show it. */
private fun PdfOpenException.failureFor(): ViewerFailure = when (reason) {
    PdfOpenFailure.PASSWORD_REQUIRED, PdfOpenFailure.WRONG_PASSWORD -> ViewerFailure.PASSWORD
    PdfOpenFailure.UNREADABLE -> ViewerFailure.UNREADABLE
    PdfOpenFailure.NO_PAGES -> ViewerFailure.NO_PAGES
    PdfOpenFailure.UNSAFE -> ViewerFailure.UNSAFE
}
