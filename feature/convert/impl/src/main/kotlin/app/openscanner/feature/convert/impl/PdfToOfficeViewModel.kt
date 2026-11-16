// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.PdfToOffice
import app.openscanner.core.domain.convert.ScanReading
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.engine.office.OfficeFormat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

/** What the PDF to document screen shows. */
data class PdfToOfficeUiState(
    /** The PDF the person chose, copied into the app. Null until one is chosen. */
    val source: StagedFile? = null,
    val pageCount: Int = 0,
    /** The format the document is written as. */
    val format: OfficeFormat = OfficeFormat.DOCX,
    /** What the person typed for the pages: empty or "all", or a range such as "2-5". */
    val pagesText: String = "",
    /** False when [pagesText] is not a range inside the document; saving is then not offered. */
    val pages: PageRange = PageRange.All,
    val pagesValid: Boolean = true,
    val phase: ConvertPhase = ConvertPhase.Choosing,
    /** Pages whose text has been read while the document is being made, out of [progressTotal]; both 0 until the work reports. */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    /**
     * The text of a scanned PDF as the recogniser read it, while the person checks it before the document is written (G-005). Null
     * when there is nothing to check, or the check has ended.
     */
    val review: ScanReading? = null,
    /** False once the person has chosen not to check the recognised text again; remembered across sessions (C4). */
    val reviewWanted: Boolean = true,
)

/** Everything the PDF to document screen can ask for. */
sealed interface PdfToOfficeAction {
    data class Picked(val uri: Uri) : PdfToOfficeAction

    data class SetFormat(val format: OfficeFormat) : PdfToOfficeAction

    data class SetPages(val text: String) : PdfToOfficeAction

    /** The person's correction of one page's recognised text (G-005). */
    data class ReviewEdit(val pageIndex: Int, val text: String) : PdfToOfficeAction

    /** Writes the document from the checked text. [skipChecks] stops the check from now on, until the tool's switch turns it on. */
    data class ReviewWrite(val skipChecks: Boolean) : PdfToOfficeAction

    /** Turns the check of scanned text on or off, and remembers it (C4). */
    data class SetReviewWanted(val wanted: Boolean) : PdfToOfficeAction

    /** Stops the save: the file the save made is removed and nothing is written. */
    data object ReviewCancel : PdfToOfficeAction

    /** Writes the document to [output], which the screen opened for the file the person named. */
    data class Save(val output: OutputStream) : PdfToOfficeAction

    /** Stops the save that is running (reading a scan can take minutes): nothing is written, and the file the save made is removed. */
    data object Stop : PdfToOfficeAction

    data object Reset : PdfToOfficeAction
}

/**
 * The PDF to document tool (M5 5.3, FR-CNV-006, 008, 009, 010): a PDF in, its text and layout out as a Word, PowerPoint, HTML,
 * Markdown, JSON or EPUB file.
 *
 * The PDF is copied when it is picked and read on a background dispatcher. The screen supplies where the file goes, because only the
 * screen holds the content resolver that opens it.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PdfToOfficeViewModel
    @Inject
    constructor(
        private val picks: PickedFiles,
        private val pdfToOffice: PdfToOffice,
        private val dispatchers: AppDispatchers,
        private val checks: ScannedTextChecks,
    ) : ViewModel() {
        private val state = MutableStateFlow(PdfToOfficeUiState())

        val uiState: StateFlow<PdfToOfficeUiState> = state.asStateFlow()

        init {
            // The remembered choice (C4). Read once: this screen is the only place that changes it.
            viewModelScope.launch {
                val wanted = checks.wanted()
                state.update { it.copy(reviewWanted = wanted) }
            }
        }

        fun onAction(action: PdfToOfficeAction) {
            when (action) {
                is PdfToOfficeAction.Picked -> pick(action.uri)

                // Another format is another file to make: the last one's "Document saved." and its Done button go, or choosing EPUB
                // after a DOCX showed "saved" for an EPUB that was never written.
                is PdfToOfficeAction.SetFormat -> state.update {
                    it.copy(format = action.format, phase = if (it.phase == ConvertPhase.Working) it.phase else ConvertPhase.Choosing)
                }

                is PdfToOfficeAction.SetPages -> setPages(action.text)

                is PdfToOfficeAction.Save -> save(action.output)

                is PdfToOfficeAction.ReviewEdit -> reviewEdit(action.pageIndex, action.text)

                is PdfToOfficeAction.ReviewWrite -> reviewWrite(action.skipChecks)

                PdfToOfficeAction.ReviewCancel -> reviewCancel()

                PdfToOfficeAction.Stop -> stop()

                is PdfToOfficeAction.SetReviewWanted -> setReviewWanted(action.wanted)

                PdfToOfficeAction.Reset -> state.update { it.copy(phase = ConvertPhase.Choosing) }
            }
        }

        private fun pick(uri: Uri) {
            // The file a running export reads must not be swapped out from under it.
            if (state.value.phase == ConvertPhase.Working) return
            viewModelScope.launch {
                val staged = picks.copy(listOf(uri)).firstOrNull()
                if (staged == null) {
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE)) }
                    return@launch
                }
                val count = pdfToOffice.pageCount(staged.file)
                // Zero pages means the PDF would not open (a password, or damage): that is what the person needs to hear. Such a file is
                // not kept as the chosen one, so the screen offers no save of it and does not name it as a document of no pages.
                if (count <= 0) {
                    val reason = pdfToOffice.failureOf(staged.file)
                    val previous = state.getAndUpdate {
                        it.copy(
                            source = null,
                            pageCount = 0,
                            pages = PageRange.All,
                            pagesText = "",
                            pagesValid = true,
                            phase = ConvertPhase.Failed(reason),
                        )
                    }.source
                    withContext(dispatchers.io) {
                        previous?.file?.delete()
                        staged.file.delete()
                    }
                    return@launch
                }
                // The file replaced is taken in the same step that installs the new one, so two picks in a row each delete the
                // file the other one replaced rather than the same old file.
                val previous = state.getAndUpdate {
                    it.copy(
                        source = staged,
                        pageCount = count,
                        pages = PageRange.All,
                        pagesText = "",
                        pagesValid = true,
                        phase = ConvertPhase.Choosing,
                    )
                }.source
                if (previous != null) withContext(dispatchers.io) { previous.file.delete() }
            }
        }

        private fun setPages(text: String) {
            state.update { current ->
                val parsed = parsePageRange(text, current.pageCount)
                current.copy(
                    pagesText = text,
                    pagesValid = parsed != null,
                    pages = parsed ?: current.pages,
                )
            }
        }

        /**
         * The stream a save is writing to while the person checks the recognised text of a scanned PDF (G-005). It is held open until the
         * check ends: written by [reviewWrite], or closed with the save by [reviewCancel].
         */
        private var held: OutputStream? = null

        /**
         * Writes the document once, and reports how it ended. A scanned PDF's text is read first: when there is some, the person checks it
         * before the document is written, unless they have chosen not to check it (G-005). The stream is closed whatever happens, except
         * while it is held for that check.
         */
        private fun save(output: OutputStream) {
            val current = state.value
            val source = current.source
            if (source == null || !current.pagesValid || current.phase == ConvertPhase.Working) {
                runCatching { output.close() }
                return
            }
            state.update { it.copy(phase = ConvertPhase.Working, progressDone = 0, progressTotal = 0) }
            runSave(output) {
                val reading = if (current.reviewWanted && pdfToOffice.canRecognise()) {
                    pdfToOffice.recognise(source.file, current.pages, onProgress = ::reportProgress)
                } else {
                    null
                }
                if (reading != null && !reading.isEmpty) {
                    held = output
                    state.update { it.copy(review = reading, progressDone = 0, progressTotal = 0) }
                } else {
                    write(source, current, output, reading)
                    state.update { it.copy(phase = ConvertPhase.Done) }
                }
            }
        }

        /** Writes the checked text: the held stream is written, and the check ends. */
        private fun reviewWrite(skipChecks: Boolean) {
            val current = state.value
            val source = current.source ?: return
            val reading = current.review ?: return
            val output = held ?: return
            held = null
            state.update { it.copy(review = null, reviewWanted = it.reviewWanted && !skipChecks, phase = ConvertPhase.Working) }
            if (skipChecks) viewModelScope.launch { checks.setWanted(false) }
            runSave(output) {
                write(source, current, output, reading)
                state.update { it.copy(phase = ConvertPhase.Done) }
            }
        }

        /**
         * Turns the check on or off and stores it. A write the disk refuses still changes the screen's own choice, so it lasts while the
         * screen is open, as the check used to.
         */
        private fun setReviewWanted(wanted: Boolean) {
            state.update { it.copy(reviewWanted = wanted) }
            viewModelScope.launch { checks.setWanted(wanted) }
        }

        /** Stops the save at the check: the held stream is closed without a document, and the file the save made is removed. */
        private fun reviewCancel() {
            val output = held ?: return
            held = null
            runCatching { output.close() }
            state.update { it.copy(review = null, phase = ConvertPhase.Cancelled) }
        }

        /** Corrects one page's recognised text: the page keeps the place its lines had on the page. */
        private fun reviewEdit(pageIndex: Int, text: String) {
            state.update { current ->
                val reading = current.review ?: return@update current
                val page = reading.page(pageIndex) ?: return@update current
                current.copy(review = reading.withPage(page.edited(text)))
            }
        }

        /** Makes the document from [current] with [scan] as the text of its scanned pages, into [output]. */
        private suspend fun write(source: StagedFile, current: PdfToOfficeUiState, output: OutputStream, scan: ScanReading?) {
            pdfToOffice.export(
                file = source.file,
                baseName = baseNameOf(source),
                format = current.format,
                pages = current.pages,
                created = java.time.Instant.now().toString(),
                output = output,
                scan = scan,
                onProgress = ::reportProgress,
            )
        }

        /** The save that is running, so [PdfToOfficeAction.Stop] can stop it. */
        private var work: Job? = null

        /** Stops the running save. At the check, it is the check's Cancel; while the text is read or written, the work is cancelled. */
        private fun stop() {
            if (held != null) {
                reviewCancel()
                return
            }
            if (state.value.phase != ConvertPhase.Working) return
            work?.cancel()
        }

        /** The screen is gone for good: a stream held for the check is closed, so the provider's file is not left open. */
        override fun onCleared() {
            held?.let { runCatching { it.close() } }
            held = null
        }

        /** Runs one save's [work] and reports how it ended. The stream is closed unless it is held for the check. */
        private fun runSave(output: OutputStream, work: suspend () -> Unit) {
            this.work = viewModelScope.launch {
                try {
                    work()
                } catch (failure: ConversionException) {
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    // A stopped save writes nothing: the screen removes the file the save dialog made.
                    state.update { if (it.phase == ConvertPhase.Working) it.copy(phase = ConvertPhase.Cancelled, review = null) else it }
                    throw cancelled
                } catch (memory: OutOfMemoryError) {
                    // A PDF whose pages do not fit in memory is too large to make at once, not a reason to close the app.
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.ARCHIVE_TOO_LARGE)) }
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                } finally {
                    if (held !== output) runCatching { output.close() }
                }
            }
        }

        private fun reportProgress(done: Int, total: Int) {
            state.update { it.copy(progressDone = done, progressTotal = total) }
        }

        /** The document's name without its extension, which names the file and its title. */
        private fun baseNameOf(source: StagedFile): String =
            source.displayName.substringBeforeLast('.').ifBlank { source.displayName }
    }
