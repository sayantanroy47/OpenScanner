// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionException
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.PdfToOffice
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.engine.office.OfficeFormat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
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
)

/** Everything the PDF to document screen can ask for. */
sealed interface PdfToOfficeAction {
    data class Picked(val uri: Uri) : PdfToOfficeAction

    data class SetFormat(val format: OfficeFormat) : PdfToOfficeAction

    data class SetPages(val text: String) : PdfToOfficeAction

    /** Writes the document to [output], which the screen opened for the file the person named. */
    data class Save(val output: OutputStream) : PdfToOfficeAction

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
    ) : ViewModel() {
        private val state = MutableStateFlow(PdfToOfficeUiState())

        val uiState: StateFlow<PdfToOfficeUiState> = state.asStateFlow()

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
                val phase = if (count > 0) ConvertPhase.Choosing else ConvertPhase.Failed(ConversionFailure.NO_PAGES)
                // The file replaced is taken in the same step that installs the new one, so two picks in a row each delete the
                // file the other one replaced rather than the same old file.
                val previous = state.getAndUpdate {
                    it.copy(
                        source = staged,
                        pageCount = count,
                        pages = PageRange.All,
                        pagesText = "",
                        pagesValid = true,
                        phase = phase,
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

        /** Writes the document once, and reports how it ended. The stream is closed whatever happens. */
        private fun save(output: OutputStream) {
            val current = state.value
            val source = current.source
            if (source == null || !current.pagesValid || current.phase == ConvertPhase.Working) {
                runCatching { output.close() }
                return
            }
            state.update { it.copy(phase = ConvertPhase.Working) }
            viewModelScope.launch {
                try {
                    pdfToOffice.export(
                        file = source.file,
                        baseName = baseNameOf(source),
                        format = current.format,
                        pages = current.pages,
                        created = java.time.Instant.now().toString(),
                        output = output,
                    )
                    state.update { it.copy(phase = ConvertPhase.Done) }
                } catch (failure: ConversionException) {
                    state.update { it.copy(phase = ConvertPhase.Failed(failure.failure)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unexpected: Exception) {
                    // Anything else must not leave the screen on Working: it is reported as a failed write.
                    state.update { it.copy(phase = ConvertPhase.Failed(ConversionFailure.WRITE_FAILED)) }
                } finally {
                    runCatching { output.close() }
                }
            }
        }

        /** The document's name without its extension, which names the file and its title. */
        private fun baseNameOf(source: StagedFile): String =
            source.displayName.substringBeforeLast('.').ifBlank { source.displayName }
    }
