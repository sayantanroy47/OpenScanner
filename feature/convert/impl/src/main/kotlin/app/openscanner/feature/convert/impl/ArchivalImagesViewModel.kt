// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ArchivalFormat
import app.openscanner.core.domain.convert.ArchivalImages
import app.openscanner.core.domain.convert.ArchivalOptions
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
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

/** What the archival screen shows. */
data class ArchivalImagesUiState(
    /** The PDF the person chose, copied into the app. Null until one is chosen. */
    val source: StagedFile? = null,
    val pageCount: Int = 0,
    val options: ArchivalOptions = ArchivalOptions(),
    /** What the person typed for the pages: empty or "all", or a range such as "2-5". */
    val pagesText: String = "",
    /** False when [pagesText] is not a range inside the document; saving is then not offered. */
    val pagesValid: Boolean = true,
    val phase: ConvertPhase = ConvertPhase.Choosing,
    /** How many pages were saved, once [phase] is [ConvertPhase.Done]. */
    val saved: Int = 0,
    /** Page progress while saving: how many pages are done out of how many. */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    /** True when the person stopped a PNG save: the folder holds the pages written before the stop, and [saved] says how many. */
    val stopped: Boolean = false,
)

/** Everything the archival screen can ask for. */
sealed interface ArchivalImagesAction {
    data class Picked(val uri: Uri) : ArchivalImagesAction

    data class SetFormat(val format: ArchivalFormat) : ArchivalImagesAction

    data class SetDpi(val dpi: Int) : ArchivalImagesAction

    data class SetPages(val text: String) : ArchivalImagesAction

    /** Saves one lossless PNG per selected page into the folder [sink] writes to. Only for the PNG format. */
    data class SavePngFiles(val sink: PictureSink) : ArchivalImagesAction

    /** Saves every selected page into one TIFF written to [output]. Only for the TIFF formats. */
    data class SaveTiff(val output: OutputStream) : ArchivalImagesAction

    /**
     * Stops the save that is running, between pages. A PNG folder keeps the pages written before the stop; a TIFF is not written, and its
     * file is removed by the screen.
     */
    data object Stop : ArchivalImagesAction

    data object Reset : ArchivalImagesAction
}

/**
 * The archival images tool (FR-CNV-013): a PDF in, its pages out as lossless PNG files or as one multi-page TIFF.
 *
 * The PDF is copied when it is picked and its pages are drawn by the document engine on a background dispatcher. The screen
 * supplies where the files go (a folder sink or a stream the provider opens), because only the screen holds the content
 * resolver that opens them. Which save the screen offers follows the format, so a save that does not match the format is ignored.
 */
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ArchivalImagesViewModel
    @Inject
    constructor(
        private val picks: PickedFiles,
        private val archive: ArchivalImages,
        private val dispatchers: AppDispatchers,
    ) : ViewModel() {
        private val state = MutableStateFlow(ArchivalImagesUiState())

        val uiState: StateFlow<ArchivalImagesUiState> = state.asStateFlow()

        fun onAction(action: ArchivalImagesAction) {
            when (action) {
                is ArchivalImagesAction.Picked -> pick(action.uri)
                is ArchivalImagesAction.SetFormat -> options { it.copy(format = action.format) }
                is ArchivalImagesAction.SetDpi -> options { it.copy(dpi = action.dpi) }
                is ArchivalImagesAction.SetPages -> setPages(action.text)
                is ArchivalImagesAction.SavePngFiles -> savePngFiles(action.sink)
                is ArchivalImagesAction.SaveTiff -> saveTiff(action.output)
                ArchivalImagesAction.Stop -> if (state.value.phase == ConvertPhase.Working) work?.cancel()
                ArchivalImagesAction.Reset -> state.update { it.copy(phase = ConvertPhase.Choosing, saved = 0, stopped = false) }
            }
        }

        private fun options(change: (ArchivalOptions) -> ArchivalOptions) {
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
                val count = archive.pageCount(staged.file)
                // Zero pages means the PDF would not open (a password, or damage): that is what the person needs to hear. Such a file is
                // not kept as the chosen one, so the screen offers no save of it and does not name it as a document of no pages.
                if (count <= 0) {
                    val reason = archive.failureOf(staged.file)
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

        private fun savePngFiles(sink: PictureSink) {
            if (state.value.options.format != ArchivalFormat.PNG) return
            save { source, options ->
                archive.exportPngFiles(source.file, baseNameOf(source), options, sink, ::reportProgress)
            }
        }

        private fun saveTiff(output: OutputStream) {
            val started = state.value.options.format != ArchivalFormat.PNG && save { source, options ->
                archive.exportTiff(source.file, options, output, ::reportProgress)
            }
            // A save that did not start must still close the stream the provider opened for it, or the file is never finished.
            if (!started) runCatching { output.close() }
        }

        /** The save that is running, so [ArchivalImagesAction.Stop] can stop it between pages. */
        private var work: Job? = null

        /** Runs one save, once at a time, and reports how it ended. False when the save did not start. */
        private fun save(write: suspend (StagedFile, ArchivalOptions) -> Int): Boolean {
            val current = state.value
            val source = current.source ?: return false
            if (!current.pagesValid || current.phase == ConvertPhase.Working) return false
            state.update { it.copy(phase = ConvertPhase.Working, progressDone = 0, progressTotal = 0, saved = 0, stopped = false) }
            work = viewModelScope.launch {
                try {
                    val written = write(source, current.options)
                    state.update { it.copy(phase = ConvertPhase.Done, saved = written) }
                } catch (failure: ConversionException) {
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    // A stopped TIFF is not written, so it is Cancelled and the screen removes its file. A stopped folder of PNG files keeps
                    // the pages written before the stop, which are whole, and the card says how many were kept.
                    state.update {
                        when {
                            it.phase != ConvertPhase.Working -> {
                                it
                            }

                            current.options.format == ArchivalFormat.PNG -> {
                                it.copy(phase = ConvertPhase.Done, saved = it.progressDone, stopped = true)
                            }

                            else -> {
                                it.copy(phase = ConvertPhase.Cancelled)
                            }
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
