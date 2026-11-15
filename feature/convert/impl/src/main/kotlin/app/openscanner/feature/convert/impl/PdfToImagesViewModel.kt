// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.PdfToImages
import app.openscanner.core.domain.convert.PdfToImagesOptions
import app.openscanner.core.domain.convert.PictureFormat
import app.openscanner.core.domain.convert.PictureSink
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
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
import java.util.concurrent.atomic.AtomicBoolean

/** What the PDF to pictures screen shows. */
data class PdfToImagesUiState(
    /** The PDF the person chose, copied into the app. Null until one is chosen. */
    val source: StagedFile? = null,
    val pageCount: Int = 0,
    val options: PdfToImagesOptions = PdfToImagesOptions(),
    /** What the person typed for the pages: empty or "all", or a range such as "2-5". */
    val pagesText: String = "",
    /** False when [pagesText] is not a range inside the document; saving is then not offered. */
    val pagesValid: Boolean = true,
    val phase: ConvertPhase = ConvertPhase.Choosing,
    /** How many pictures were saved, once [phase] is [ConvertPhase.Done]. */
    val saved: Int = 0,
    /** Page progress while saving: how many pages are done out of how many. */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    /** True when the person stopped a ZIP save before its last page: the archive holds only the pages written, and [saved] says how many. */
    val stopped: Boolean = false,
)

/** Everything the PDF to pictures screen can ask for. */
sealed interface PdfToImagesAction {
    data class Picked(val uri: Uri) : PdfToImagesAction

    data class SetFormat(val format: PictureFormat) : PdfToImagesAction

    data class SetDpi(val dpi: Int) : PdfToImagesAction

    data class SetQuality(val quality: Int) : PdfToImagesAction

    data class SetPages(val text: String) : PdfToImagesAction

    data class SetAsZip(val asZip: Boolean) : PdfToImagesAction

    /** Saves every selected page into one ZIP written to [output]. */
    data class SaveZip(val output: OutputStream) : PdfToImagesAction

    /** Saves one picture per selected page into the folder [sink] writes to. */
    data class SaveFolder(val sink: PictureSink) : PdfToImagesAction

    /** Stops a ZIP save before its next page: the archive is finished with the pages written so far (A5-018). */
    data object StopZip : PdfToImagesAction

    /** Stops a folder save before its next page: the pictures written so far stay in the folder, and the card says so. */
    data object Stop : PdfToImagesAction

    data object Reset : PdfToImagesAction
}

/**
 * The page range the person typed, read against a document of [pageCount] pages (FR-CNV-002).
 *
 * Empty or "all" is every page. "5" is one page and "2-5" is an inclusive range, in either order. Anything else, or a page
 * the document does not have, is null, so the screen can say why saving is not offered. Internal so a test can pin it.
 */
internal fun parsePageRange(text: String, pageCount: Int): PageRange? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) return PageRange.All
    val match = Regex("""(\d+)(?:\s*-\s*(\d+))?""").matchEntire(trimmed) ?: return null
    val from = match.groupValues[1].toIntOrNull() ?: return null
    val to = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: from
    if (from < 1 || to < 1 || from > pageCount || to > pageCount) return null
    return if (from == to) PageRange.Single(from - 1) else PageRange.Span(from, to)
}

/**
 * The PDF to pictures tool (FR-CNV-002): a PDF in, its pages out as pictures in a ZIP or as one file per page.
 *
 * The PDF is copied when it is picked and its pages are drawn by the document engine on a background dispatcher. The
 * screen supplies where the pictures go (a ZIP stream or a folder sink), because only the screen holds the content
 * resolver that opens them.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PdfToImagesViewModel
    @Inject
    constructor(
        private val picks: PickedFiles,
        private val pdfToImages: PdfToImages,
        private val dispatchers: AppDispatchers,
    ) : ViewModel() {
        private val state = MutableStateFlow(PdfToImagesUiState())

        val uiState: StateFlow<PdfToImagesUiState> = state.asStateFlow()

        fun onAction(action: PdfToImagesAction) {
            when (action) {
                is PdfToImagesAction.Picked -> pick(action.uri)
                is PdfToImagesAction.SetFormat -> options { it.copy(format = action.format) }
                is PdfToImagesAction.SetDpi -> options { it.copy(dpi = action.dpi) }
                is PdfToImagesAction.SetQuality -> options { it.copy(quality = action.quality) }
                is PdfToImagesAction.SetPages -> setPages(action.text)
                is PdfToImagesAction.SetAsZip -> options { it.copy(asZip = action.asZip) }
                is PdfToImagesAction.SaveZip -> saveZip(action.output)
                is PdfToImagesAction.SaveFolder -> saveFolder(action.sink)
                PdfToImagesAction.StopZip -> stopRequested.set(true)
                PdfToImagesAction.Stop -> if (state.value.phase == ConvertPhase.Working) work?.cancel()
                PdfToImagesAction.Reset -> state.update { it.copy(phase = ConvertPhase.Choosing, saved = 0, stopped = false) }
            }
        }

        private fun options(change: (PdfToImagesOptions) -> PdfToImagesOptions) {
            state.update { it.copy(options = change(it.options)) }
        }

        private fun pick(uri: Uri) {
            // The file a running save reads must not be swapped out from under it.
            if (state.value.phase == ConvertPhase.Working) return
            viewModelScope.launch {
                val staged = picks.copy(listOf(uri)).firstOrNull()
                if (staged == null) {
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE)) }
                    return@launch
                }
                val count = pdfToImages.pageCount(staged.file)
                // Zero pages means the PDF would not open (a password, or damage): that is what the person needs to hear. Such a file is
                // not kept as the chosen one, so the screen offers no save of it and does not name it as a document of no pages.
                if (count <= 0) {
                    val reason = pdfToImages.failureOf(staged.file)
                    val previous = state.getAndUpdate {
                        it.copy(
                            source = null,
                            pageCount = 0,
                            options = it.options.copy(pages = PageRange.All),
                            pagesText = "",
                            pagesValid = true,
                            phase = ConvertPhase.Failed(reason),
                            saved = 0,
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
                        options = it.options.copy(pages = PageRange.All),
                        pagesText = "",
                        pagesValid = true,
                        phase = ConvertPhase.Choosing,
                        saved = 0,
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
                    options = if (parsed != null) current.options.copy(pages = parsed) else current.options,
                )
            }
        }

        /** Set by [PdfToImagesAction.StopZip]; read between pages by the ZIP save, which then finishes the archive it has. */
        private val stopRequested = AtomicBoolean(false)

        private fun saveZip(output: OutputStream) {
            val started = save { source, options ->
                val zipped = options.copy(asZip = true)
                val archive = pdfToImages.exportZip(
                    source.file,
                    baseNameOf(source),
                    zipped,
                    output,
                    ::reportProgress,
                    stop = { stopRequested.get() },
                )
                // The total is told even when the stop came before the first page, so "stopped" is judged against the pages asked for:
                // with no page written the progress had never reported it, and a stop at once read as a finished save of no pictures.
                reportProgress(archive.written, archive.total)
                archive.written
            }
            // A save that did not start must still close the stream the provider opened for it, or the file is never finished.
            if (!started) runCatching { output.close() }
        }

        private fun saveFolder(sink: PictureSink) {
            save { source, options ->
                val perPage = options.copy(asZip = false)
                pdfToImages.exportFiles(source.file, baseNameOf(source), perPage, sink, ::reportProgress)
            }
        }

        /** The save that is running, so [PdfToImagesAction.Stop] can stop a folder save between its pages. */
        private var work: Job? = null

        /** Runs one save, once at a time, and reports how it ended. False when the save did not start. */
        private fun save(write: suspend (StagedFile, PdfToImagesOptions) -> Int): Boolean {
            val current = state.value
            val source = current.source ?: return false
            if (!current.pagesValid || current.phase == ConvertPhase.Working) return false
            stopRequested.set(false)
            state.update { it.copy(phase = ConvertPhase.Working, progressDone = 0, progressTotal = 0, saved = 0, stopped = false) }
            work = viewModelScope.launch {
                try {
                    val written = write(source, current.options)
                    // A save the person stopped before its last page says so; its archive is complete as far as it goes.
                    state.update {
                        it.copy(phase = ConvertPhase.Done, saved = written, stopped = stopRequested.get() && written < it.progressTotal)
                    }
                } catch (failure: ConversionException) {
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    // A folder save stopped from the screen stops between pages, so the pictures already written are whole: they stay, and
                    // the card says how many were kept. The archive of a stopped ZIP is finished by its own stop, not by this path.
                    state.update {
                        if (it.phase == ConvertPhase.Working) {
                            it.copy(phase = ConvertPhase.Done, saved = it.progressDone, stopped = true)
                        } else {
                            it
                        }
                    }
                    throw cancelled
                } catch (memory: OutOfMemoryError) {
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.ARCHIVE_TOO_LARGE)) }
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                }
            }
            return true
        }

        private fun reportProgress(done: Int, total: Int) {
            state.update { it.copy(progressDone = done, progressTotal = total) }
        }

        /** The document's name without its extension, which names each picture. */
        private fun baseNameOf(source: StagedFile): String =
            source.displayName.substringBeforeLast('.').ifBlank { source.displayName }
    }
